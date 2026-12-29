//! Fuzzy filename search over an on-demand, session-scoped index.
//!
//! Design:
//! - Discovery walks shared storage once, on demand, cancellably,
//!   with a hard memory cap. It never runs at app launch.
//! - Matching reuses a single `nucleo::Matcher` instance.
//! - Scoring is delegated to Nucleo; match highlighting is computed
//!   with a cheap deterministic subsequence pass (no extra allocation
//!   beyond the index vector itself).
//! - All heavy work happens on the caller's thread; Kotlin drives it
//!   from a background coroutine.

use std::sync::{Arc, Mutex};

use nucleo::pattern::{AtomKind, CaseMatching, Normalization, Pattern};
use nucleo::{Matcher, Utf32Str};

use crate::cancellation::CancellationToken;
use crate::entry::FileEntry;
use crate::errors::{Result, RustCoreError};
use crate::file_types::FileCategory;
use crate::scanner::scan_dir;

/// One search result. `match_indices` are byte offsets into `name`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SearchHit {
    pub name: String,
    pub path: String,
    /// Containing directory, shown under the result row.
    pub parent: String,
    pub is_dir: bool,
    pub category: FileCategory,
    pub score: u32,
    pub match_indices: Vec<u32>,
}

/// Session-scoped search index with an internal memory cap.
#[derive(uniffi::Object)]
pub struct SearchIndex {
    inner: Mutex<IndexInner>,
    /// Reused matcher; rebuilt only when the query changes shape.
    matcher: Mutex<Matcher>,
    /// Serialises full discovery walks with `clear()` so a cancelled walk
    /// can never append stale entries after the collection was reset.
    discovery: Mutex<()>,
    max_entries: usize,
}

struct IndexInner {
    entries: Vec<FileEntry>,
    complete: bool,
    truncated: bool,
}

#[uniffi::export]
impl SearchIndex {
    /// `max_entries` bounds the in-memory collection (rough guide:
    /// 20k entries ≈ a few MB with names and paths).
    #[uniffi::constructor]
    pub fn new(max_entries: u32) -> Self {
        Self {
            inner: Mutex::new(IndexInner {
                entries: Vec::new(),
                complete: false,
                truncated: false,
            }),
            // One 135KB matcher for the process lifetime; reused for
            // every query. Pattern parsing per query is cheap.
            matcher: Mutex::new(Matcher::default()),
            discovery: Mutex::new(()),
            max_entries: max_entries as usize,
        }
    }

    /// Walk `root` recursively, appending metadata to the index.
    /// Runs on the calling thread; Kotlin must call this off the UI
    /// thread. Individual unreadable directories are skipped.
    pub fn discover(&self, root: &str, token: Arc<CancellationToken>) -> Result<()> {
        let _guard = self.discovery.lock().unwrap();
        let mut stack = vec![root.to_string()];
        let mut queue: Vec<String> = Vec::new();

        while let Some(dir) = stack.pop() {
            token.check()?;

            let mut entries = match scan_dir(&dir, &token) {
                Ok(entries) => entries,
                // Inaccessible subtree: skip, keep going.
                Err(RustCoreError::Cancelled) => return Err(RustCoreError::cancelled()),
                Err(_) => continue,
            };

            {
                let mut inner = self.inner.lock().unwrap();
                for entry in entries.drain(..) {
                    if inner.entries.len() >= self.max_entries {
                        inner.truncated = true;
                        inner.complete = true;
                        return Ok(());
                    }
                    if entry.is_dir {
                        queue.push(entry.path.clone());
                    }
                    inner.entries.push(entry);
                }
            }

            // Keep the walk breadth-friendly and the stack shallow.
            while let Some(next) = queue.pop() {
                stack.push(next);
            }
        }

        let mut inner = self.inner.lock().unwrap();
        inner.complete = true;
        Ok(())
    }

    /// Progress snapshot for the UI (entry count + completion state).
    pub fn status(&self) -> IndexStatus {
        let inner = self.inner.lock().unwrap();
        IndexStatus {
            discovered: inner.entries.len() as u32,
            complete: inner.complete,
            truncated: inner.truncated,
        }
    }

    /// Fuzzy-search the index. The Matcher instance is reused across
    /// calls; only the (cheap) Pattern is rebuilt per query.
    /// Checks the cancellation token periodically so obsolete queries
    /// stop early on large indexes.
    pub fn search(
        &self,
        query: &str,
        limit: u32,
        token: Arc<CancellationToken>,
    ) -> Result<Vec<SearchHit>> {
        token.check()?;
        if query.trim().is_empty() {
            return Ok(Vec::new());
        }

        let pattern =
            Pattern::new(query, CaseMatching::Ignore, Normalization::Smart, AtomKind::Fuzzy);
        if pattern.atoms.is_empty() {
            return Ok(Vec::new());
        }

        let mut matcher = self.matcher.lock().unwrap();
        let mut norm_buf: Vec<char> = Vec::new();

        let inner = self.inner.lock().unwrap();
        let mut scored: Vec<(u32, usize)> = Vec::new();

        for (idx, entry) in inner.entries.iter().enumerate() {
            if idx % 256 == 0 {
                token.check()?;
            }
            let haystack = Utf32Str::new(&entry.name, &mut norm_buf);
            if let Some(score) = pattern.score(haystack, &mut matcher) {
                scored.push((score, idx));
            }
        }

        // Best first; deterministic tie-break on name.
        scored.sort_by(|a, b| {
            b.0.cmp(&a.0).then_with(|| {
                inner.entries[a.1].name.cmp(&inner.entries[b.1].name)
            })
        });
        scored.truncate((limit as usize).max(1));

        Ok(scored
            .into_iter()
            .map(|(score, idx)| {
                let entry = &inner.entries[idx];
                SearchHit {
                    name: entry.name.clone(),
                    path: entry.path.clone(),
                    parent: entry.parent_dir().to_string(),
                    is_dir: entry.is_dir,
                    category: entry.category,
                    score,
                    match_indices: highlight_indices(&entry.name, query),
                }
            })
            .collect())
    }

    pub fn clear(&self) {
        let _guard = self.discovery.lock().unwrap();
        let mut inner = self.inner.lock().unwrap();
        inner.entries.clear();
        inner.complete = false;
        inner.truncated = false;
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct IndexStatus {
    pub discovered: u32,
    pub complete: bool,
    pub truncated: bool,
}

/// Cheap deterministic subsequence highlighting.
/// Returns UTF-8 byte offsets of query characters consumed greedily,
/// case-insensitively. Used instead of Nucleo's internal indices
/// because those are grapheme indices, not byte offsets, and Compose
/// highlighting needs byte offsets.
fn highlight_indices(name: &str, query: &str) -> Vec<u32> {
    let mut out = Vec::new();
    let query_clean: Vec<char> = query.chars().filter(|c| !c.is_whitespace()).collect();
    if query_clean.is_empty() {
        return out;
    }

    let mut q_iter = query_clean.iter().peekable();
    for (byte_idx, ch) in name.char_indices() {
        if let Some(&qc) = q_iter.peek() {
            if ch == *qc || ch.to_lowercase().next() == Some(qc.to_ascii_lowercase()) {
                out.push(byte_idx as u32);
                q_iter.next();
            }
        }
        if q_iter.peek().is_none() {
            break;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir(name: &str) -> PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!(
            "fm_search_{}_{}_{}",
            name,
            std::process::id(),
            SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir_all(&p).unwrap();
        p
    }

    fn index_with(files: &[&str]) -> (SearchIndex, PathBuf) {
        let dir = temp_dir("idx");
        for f in files {
            let path = dir.join(f);
            if let Some(parent) = path.parent() {
                if parent != dir.as_path() {
                    fs::create_dir_all(parent).unwrap();
                }
            }
            fs::write(&path, b"x").unwrap();
        }
        let index = SearchIndex::new(10_000);
        index.discover(dir.to_str().unwrap(), Arc::new(CancellationToken::new())).unwrap();
        (index, dir)
    }

    #[test]
    fn discovery_collects_files_and_dirs() {
        // alpha.txt, sub (dir), sub/gamma.md, top.txt = 4 entries.
        let (index, dir) = index_with(&["alpha.txt", "sub/gamma.md", "top.txt"]);
        let status = index.status();
        assert!(status.complete);
        assert_eq!(status.discovered, 4);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn fuzzy_match_finds_spread_characters() {
        let (index, dir) = index_with(&["vacation_photos_2023.jpg", "notes.txt", "vid.mp4"]);
        let hits = index.search("vtnpts", 10, Arc::new(CancellationToken::new())).unwrap();
        assert!(!hits.is_empty());
        assert_eq!(hits[0].name, "vacation_photos_2023.jpg");
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn search_is_case_insensitive() {
        let (index, dir) = index_with(&["Report.pdf"]);
        let hits = index.search("report", 10, Arc::new(CancellationToken::new())).unwrap();
        assert_eq!(hits.len(), 1);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn unicode_queries_and_names() {
        let (index, dir) = index_with(&["отчёт final.txt", "日本語doc.md"]);
        // о-т-ч is a subsequence of "отчёт".
        let hits = index.search("отч", 10, Arc::new(CancellationToken::new())).unwrap();
        assert_eq!(hits.len(), 1);
        let hits = index.search("nihongo", 10, Arc::new(CancellationToken::new())).unwrap();
        // Smart normalisation should still find the CJK file loosely,
        // but at minimum the query must not crash or panic.
        let _ = hits;
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn better_matches_rank_first() {
        let (index, dir) = index_with(&["report_final.txt", "xreportx.txt", "r_e_p_o_r_t.txt"]);
        let hits = index.search("report", 10, Arc::new(CancellationToken::new())).unwrap();
        assert_eq!(hits[0].name, "report_final.txt");
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn empty_query_returns_nothing() {
        let (index, dir) = index_with(&["a.txt"]);
        assert!(index.search("", 10, Arc::new(CancellationToken::new())).unwrap().is_empty());
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn highlight_marks_subsequence() {
        // v@0, c@2, p@9 in "vacation_photos.jpg"
        let idx = highlight_indices("vacation_photos.jpg", "vcp");
        assert_eq!(idx, vec![0, 2, 9]);
        let idx = highlight_indices("abc", "xyz");
        assert!(idx.is_empty());
    }

    #[test]
    fn discovery_respects_max_entries() {
        let dir = temp_dir("cap");
        for i in 0..50 {
            fs::write(dir.join(format!("f{i}.txt")), b"x").unwrap();
        }
        let index = SearchIndex::new(10);
        index.discover(dir.to_str().unwrap(), Arc::new(CancellationToken::new())).unwrap();
        let status = index.status();
        assert_eq!(status.discovered, 10);
        assert!(status.truncated);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn cancelled_search_returns_error() {
        let (index, dir) = index_with(&["alpha.txt", "beta.txt"]);
        let t = Arc::new(CancellationToken::new());
        t.cancel();
        let err = index.search("alpha", 10, t).unwrap_err();
        assert!(matches!(err, RustCoreError::Cancelled));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn cancelled_discovery_returns_error() {
        let dir = temp_dir("cancel");
        for i in 0..20 {
            fs::write(dir.join(format!("f{i}")), b"x").unwrap();
        }
        let index = SearchIndex::new(10_000);
        let t = Arc::new(CancellationToken::new());
        t.cancel();
        let err = index.discover(dir.to_str().unwrap(), t.clone()).unwrap_err();
        assert!(matches!(err, RustCoreError::Cancelled));
        fs::remove_dir_all(&dir).unwrap();
    }
}