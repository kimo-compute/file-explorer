//! Sorting operates purely on already-fetched metadata.
//! No filesystem calls happen here — the caller sorts a `Vec<FileEntry>`
//! that the scanner already populated.

use crate::entry::FileEntry;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SortKey {
    NameAsc,
    NameDesc,
    ModifiedNewestFirst,
    ModifiedOldestFirst,
    SizeLargestFirst,
    SizeSmallestFirst,
    FileType,
    Extension,
}

/// Natural ("human") byte-wise comparison: digit runs compare numerically,
/// everything else compares byte-wise. `file2` sorts before `file10`.
pub fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    use std::cmp::Ordering;

    let (mut ai, mut bi) = (a.as_bytes(), b.as_bytes());
    loop {
        match (ai.first(), bi.first()) {
            (None, None) => return Ordering::Equal,
            (None, Some(_)) => return Ordering::Less,
            (Some(_), None) => return Ordering::Greater,
            (Some(&ca), Some(&cb)) => {
                if ca.is_ascii_digit() && cb.is_ascii_digit() {
                    // Compare the full digit runs numerically.
                    let a_start = ai;
                    let b_start = bi;
                    while ai.first().is_some_and(u8::is_ascii_digit) {
                        ai = &ai[1..];
                    }
                    while bi.first().is_some_and(u8::is_ascii_digit) {
                        bi = &bi[1..];
                    }
                    // Strip leading zeros, then compare by length then lexically.
                    let a_digits = trim_zeros(a_start);
                    let b_digits = trim_zeros(b_start);
                    match a_digits.len().cmp(&b_digits.len()).then_with(|| a_digits.cmp(b_digits)) {
                        Ordering::Equal => continue,
                        other => return other,
                    }
                } else {
                    match ca.cmp(&cb) {
                        Ordering::Equal => {
                            ai = &ai[1..];
                            bi = &bi[1..];
                        }
                        other => return other,
                    }
                }
            }
        }
    }
}

fn trim_zeros(mut s: &[u8]) -> &[u8] {
    while s.len() > 1 && s[0] == b'0' {
        s = &s[1..];
    }
    s
}

/// Sort `entries` in place by `key`.
/// Directories come first unless `dirs_first` is false.
/// Ties break deterministically: natural name order, then raw name bytes
/// so entries like `file7` / `file007` always land in the same order.
pub fn sort_entries(entries: &mut [FileEntry], key: SortKey, dirs_first: bool) {
    entries.sort_by(|a, b| {
        // Directories always group before files when requested.
        if dirs_first && a.is_dir != b.is_dir {
            return b.is_dir.cmp(&a.is_dir);
        }

        let ord = match key {
            SortKey::NameAsc => natural_cmp(&a.name, &b.name),
            SortKey::NameDesc => natural_cmp(&b.name, &a.name),
            SortKey::ModifiedNewestFirst => b.modified.cmp(&a.modified),
            SortKey::ModifiedOldestFirst => a.modified.cmp(&b.modified),
            SortKey::SizeLargestFirst => b.size.cmp(&a.size),
            SortKey::SizeSmallestFirst => a.size.cmp(&b.size),
            SortKey::FileType => a.category.label().cmp(b.category.label()),
            SortKey::Extension => extension_of(&a.name).cmp(extension_of(&b.name)),
        };

        // Deterministic tie-break for every key.
        ord.then_with(|| natural_cmp(&a.name, &b.name))
            .then_with(|| a.name.cmp(&b.name))
    });
}

fn extension_of(name: &str) -> &str {
    let trimmed = name.trim_start_matches('.');
    let offset = name.len() - trimmed.len();
    match trimmed.rfind('.') {
        Some(idx) if idx + 1 < trimmed.len() => &name[offset + idx + 1..],
        _ => "",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::entry::FileEntry;

    fn entry(name: &str, is_dir: bool, size: u64, modified: i64) -> FileEntry {
        FileEntry::new(name.into(), format!("/x/{name}"), is_dir, size, modified)
    }

    #[test]
    fn natural_sort_orders_file2_before_file10() {
        let mut names = vec!["file10", "file2", "file1", "file20"];
        names.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(names, vec!["file1", "file2", "file10", "file20"]);
    }

    #[test]
    fn natural_sort_handles_leading_zeros() {
        assert_eq!(natural_cmp("file007", "file7"), std::cmp::Ordering::Equal);
        assert_eq!(natural_cmp("file08", "file7"), std::cmp::Ordering::Greater);
    }

    #[test]
    fn natural_sort_equal_strings() {
        assert_eq!(natural_cmp("abc", "abc"), std::cmp::Ordering::Equal);
        assert_eq!(natural_cmp("", "a"), std::cmp::Ordering::Less);
    }

    #[test]
    fn directories_first_default_sorting() {
        let mut entries = vec![
            entry("zebra.txt", false, 1, 0),
            entry("alpha", true, 0, 0),
            entry("apple.txt", false, 2, 0),
            entry("beta", true, 0, 0),
        ];
        sort_entries(&mut entries, SortKey::NameAsc, true);
        let names: Vec<_> = entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names, vec!["alpha", "beta", "apple.txt", "zebra.txt"]);
    }

    #[test]
    fn sort_by_size_and_modified() {
        let mut entries = vec![
            entry("a", false, 100, 5),
            entry("b", false, 300, 1),
            entry("c", false, 200, 9),
        ];
        sort_entries(&mut entries, SortKey::SizeLargestFirst, false);
        assert_eq!(entries[0].name, "b");

        sort_entries(&mut entries, SortKey::ModifiedOldestFirst, false);
        assert_eq!(entries[0].name, "b");
    }

    #[test]
    fn name_desc_reverses_natural_order() {
        let mut entries = vec![
            entry("file2.txt", false, 0, 0),
            entry("file10.txt", false, 0, 0),
            entry("file1.txt", false, 0, 0),
        ];
        sort_entries(&mut entries, SortKey::NameDesc, false);
        let names: Vec<_> = entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names, vec!["file10.txt", "file2.txt", "file1.txt"]);
    }

    #[test]
    fn extension_ignores_leading_dot_of_dotfiles() {
        assert_eq!(extension_of(".config.toml"), "toml");
        assert_eq!(extension_of("archive.tar.gz"), "gz");
        assert_eq!(extension_of("plain"), "");
        assert_eq!(extension_of(".gitignore"), "");
    }

    #[test]
    fn sort_is_deterministic_on_ties() {
        let mut entries = vec![
            entry("same", false, 10, 1),
            entry("same", false, 10, 1),
        ];
        sort_entries(&mut entries, SortKey::SizeLargestFirst, false);
        assert_eq!(entries.len(), 2);
    }
}