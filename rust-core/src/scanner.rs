//! Lazy, single-directory enumeration plus a bounded LRU cache
//! of recently visited listings.
//!
//! Rules enforced here:
//! - Only the requested directory is read; never recursive.
//! - File contents are never read.
//! - Symlinks are never followed (DirEntry::file_type is lstat-based).
//! - Individual entry failures are skipped, not fatal.
//! - The scan checks the cancellation token periodically.

use std::collections::{HashMap, VecDeque};
use std::fs;
use std::sync::Mutex;
use std::time::UNIX_EPOCH;

use crate::cancellation::CancellationToken;
use crate::entry::FileEntry;
use crate::errors::{Result, RustCoreError};

/// Check the token every N entries so huge directories stay responsive
/// without an atomic load per entry.
const CHECK_EVERY: u32 = 256;

/// Enumerate one directory. Returns entries with metadata obtained
/// from `DirEntry` (no `stat` on contents, no content reads).
pub fn scan_dir(path: &str, token: &CancellationToken) -> Result<Vec<FileEntry>> {
    token.check()?;

    let read = fs::read_dir(path).map_err(|e| RustCoreError::from_io(path, e))?;

    let mut entries = Vec::with_capacity(64);
    let mut counter = 0u32;

    for item in read {
        counter += 1;
        if counter % CHECK_EVERY == 0 {
            token.check()?;
        }

        let Ok(dir_entry) = item else {
            // Inaccessible entry: skip, keep scanning the rest.
            continue;
        };

        let name = dir_entry.file_name().to_string_lossy().into_owned();

        // file_type() comes from readdir metadata; it does not follow links.
        let file_type = match dir_entry.file_type() {
            Ok(ft) => ft,
            Err(_) => continue,
        };

        // Never follow symlinks: surface them as files with unknown size.
        let is_dir = file_type.is_dir();
        let is_symlink = file_type.is_symlink();

        // Symlinks are never followed and carry no reliable metadata.
        // Directories keep their mtime for date sorting but report size 0
        // (we never compute recursive folder sizes during enumeration).
        let (size, modified) = if is_symlink {
            (0u64, 0i64)
        } else {
            match dir_entry.metadata() {
                Ok(md) => {
                    let size = if is_dir { 0 } else { md.len() };
                    let modified = md
                        .modified()
                        .ok()
                        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                        .map(|d| d.as_secs() as i64)
                        .unwrap_or(0);
                    (size, modified)
                }
                Err(_) => (0, 0),
            }
        };

        let path_str = format!("{}/{}", path.trim_end_matches('/'), name);
        entries.push(FileEntry::new(name, path_str, is_dir, size, modified));
    }

    Ok(entries)
}

/// Bounded LRU cache of directory listings.
/// Memory bound = `capacity` listings; each listing is just the entries
/// already in memory, so the bound is entry-count driven.
pub struct DirectoryCache {
    capacity: usize,
    map: Mutex<HashMap<String, Vec<FileEntry>>>,
    order: Mutex<VecDeque<String>>,
}

impl DirectoryCache {
    pub fn new(capacity: usize) -> Self {
        Self {
            capacity: capacity.max(1),
            map: Mutex::new(HashMap::new()),
            order: Mutex::new(VecDeque::new()),
        }
    }

    fn touch(&self, key: &str) {
        let mut order = self.order.lock().unwrap();
        order.retain(|k| k != key);
        order.push_back(key.to_string());
    }

    pub fn get(&self, path: &str) -> Option<Vec<FileEntry>> {
        let map = self.map.lock().unwrap();
        let entries = map.get(path)?.clone();
        drop(map);
        self.touch(path);
        Some(entries)
    }

    pub fn put(&self, path: &str, entries: Vec<FileEntry>) {
        {
            let mut map = self.map.lock().unwrap();
            map.insert(path.to_string(), entries);
        }

        {
            let mut order = self.order.lock().unwrap();
            order.retain(|k| k != path);
            order.push_back(path.to_string());
            while order.len() > self.capacity {
                if let Some(evicted) = order.pop_front() {
                    let mut map = self.map.lock().unwrap();
                    map.remove(&evicted);
                }
            }
        }
    }

    /// Drop one listing (used after mutations in that directory).
    pub fn invalidate(&self, path: &str) {
        {
            let mut map = self.map.lock().unwrap();
            map.remove(path);
        }
        let mut order = self.order.lock().unwrap();
        order.retain(|k| k != path);
    }

    pub fn clear(&self) {
        self.map.lock().unwrap().clear();
        self.order.lock().unwrap().clear();
    }

    pub fn len(&self) -> usize {
        self.map.lock().unwrap().len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::path::PathBuf;
    use std::time::SystemTime;

    fn temp_dir(name: &str) -> PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!(
            "fm_scanner_test_{}_{}_{}",
            name,
            std::process::id(),
            SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir_all(&p).unwrap();
        p
    }

    fn token() -> CancellationToken {
        CancellationToken::new()
    }

    #[test]
    fn scans_flat_directory_with_metadata() {
        let dir = temp_dir("flat");
        fs::write(dir.join("a.txt"), b"hello").unwrap();
        fs::create_dir(dir.join("sub")).unwrap();

        let entries = scan_dir(dir.to_str().unwrap(), &token()).unwrap();
        assert_eq!(entries.len(), 2);

        let a = entries.iter().find(|e| e.name == "a.txt").unwrap();
        assert!(!a.is_dir);
        assert_eq!(a.size, 5);
        assert!(a.modified > 0);

        let sub = entries.iter().find(|e| e.name == "sub").unwrap();
        assert!(sub.is_dir);
        assert_eq!(sub.size, 0);

        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn empty_directory_scans_cleanly() {
        let dir = temp_dir("empty");
        let entries = scan_dir(dir.to_str().unwrap(), &token()).unwrap();
        assert!(entries.is_empty());
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn missing_directory_errors() {
        let err = scan_dir("/definitely/not/here/xyz", &token()).unwrap_err();
        assert!(matches!(err, RustCoreError::NotFound(_)));
    }

    #[test]
    fn cancelled_scan_returns_cancelled() {
        let dir = temp_dir("cancel");
        for i in 0..1000 {
            fs::write(dir.join(format!("f{i}.txt")), b"x").unwrap();
        }
        let t = token();
        t.cancel();
        let err = scan_dir(dir.to_str().unwrap(), &t).unwrap_err();
        assert!(matches!(err, RustCoreError::Cancelled));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn hidden_files_are_listed() {
        let dir = temp_dir("hidden");
        fs::write(dir.join(".hidden"), b"x").unwrap();
        fs::write(dir.join("visible"), b"x").unwrap();
        let entries = scan_dir(dir.to_str().unwrap(), &token()).unwrap();
        assert_eq!(entries.len(), 2);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn unicode_names_survive() {
        let dir = temp_dir("unicode");
        fs::write(dir.join("日本語🎉.txt"), b"x").unwrap();
        let entries = scan_dir(dir.to_str().unwrap(), &token()).unwrap();
        assert_eq!(entries[0].name, "日本語🎉.txt");
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn cache_evicts_beyond_capacity() {
        let cache = DirectoryCache::new(2);
        let e = || vec![FileEntry::new("x".into(), "/x".into(), false, 0, 0)];
        cache.put("/a", e());
        cache.put("/b", e());
        cache.put("/c", e());
        assert_eq!(cache.len(), 2);
        assert!(cache.get("/a").is_none());
        assert!(cache.get("/b").is_some());
        assert!(cache.get("/c").is_some());
    }

    #[test]
    fn cache_lru_order_and_invalidate() {
        let cache = DirectoryCache::new(2);
        let e = || vec![FileEntry::new("x".into(), "/x".into(), false, 0, 0)];
        cache.put("/a", e());
        cache.put("/b", e());
        // Touch /a so /b becomes the eviction candidate.
        let _ = cache.get("/a");
        cache.invalidate("/b");
        assert!(cache.get("/b").is_none());
        assert!(cache.get("/a").is_some());
    }
}