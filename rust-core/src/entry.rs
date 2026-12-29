//! The single metadata record that crosses the FFI boundary.
//! One flat struct, no nested objects, no shared buffers.

use crate::file_types::{category_for, FileCategory};

#[derive(Debug, Clone, uniffi::Record)]
pub struct FileEntry {
    /// File or folder name (not the full path).
    pub name: String,
    /// Full filesystem path of this entry.
    pub path: String,
    pub is_dir: bool,
    /// Size in bytes; 0 for directories and unreadable entries.
    pub size: u64,
    /// Last modification time, Unix seconds; 0 when unknown.
    pub modified: i64,
    pub category: FileCategory,
}

impl FileEntry {
    /// Build an entry from a name plus optionally-queried metadata.
    /// Missing metadata degrades gracefully (size 0, modified 0, Unknown).
    pub fn new(name: String, path: String, is_dir: bool, size: u64, modified: i64) -> Self {
        let category = category_for(&name, is_dir);
        Self { name, path, is_dir, size, modified, category }
    }

    pub fn parent_dir(&self) -> &str {
        match self.path.rfind('/') {
            Some(0) => "/",
            Some(idx) => &self.path[..idx],
            None => "/",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parent_dir_extraction() {
        let e = FileEntry::new("a.txt".into(), "/storage/emulated/0/a.txt".into(), false, 1, 0);
        assert_eq!(e.parent_dir(), "/storage/emulated/0");

        let e = FileEntry::new("b".into(), "/b".into(), true, 0, 0);
        assert_eq!(e.parent_dir(), "/");
    }
}