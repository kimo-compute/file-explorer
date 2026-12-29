//! Mutating filesystem operations: create, rename, delete, copy, move.
//! All run synchronously; Kotlin drives them on a background dispatcher.

use std::fs;
use std::path::Path;

use crate::cancellation::CancellationToken;
use crate::entry::FileEntry;
use crate::errors::{Result, RustCoreError};

/// Validate a single path component. Rejects empty names, separators,
/// parent references, NUL bytes and pure-dot names.
pub fn validate_name(name: &str) -> Result<()> {
    if name.is_empty() {
        return Err(RustCoreError::InvalidName("name is empty".into()));
    }
    if name == "." || name == ".." {
        return Err(RustCoreError::InvalidName(format!("'{name}' is not allowed")));
    }
    if name.contains('/') || name.contains('\0') {
        return Err(RustCoreError::InvalidName(format!("'{name}' contains invalid characters")));
    }
    if name.trim() != name {
        return Err(RustCoreError::InvalidName("name has leading/trailing whitespace".into()));
    }
    if name.len() > 255 {
        return Err(RustCoreError::InvalidName("name is longer than 255 bytes".into()));
    }
    if name.chars().any(|c| c.is_control()) {
        return Err(RustCoreError::InvalidName("name contains control characters".into()));
    }
    Ok(())
}

/// Refuse to copy/move a directory into itself or one of its descendants.
/// Canonicalising both paths makes this robust against `..` and symlink tricks.
fn ensure_safe_destination(source: &str, dest_parent: &str) -> Result<()> {
    let src = Path::new(source);
    if !src.is_dir() {
        return Ok(());
    }
    let src_canon = fs::canonicalize(src)
        .map_err(|e| RustCoreError::from_io(source, e))?;
    let dest_canon = fs::canonicalize(dest_parent)
        .map_err(|e| RustCoreError::from_io(dest_parent, e))?;
    if dest_canon == src_canon || dest_canon.starts_with(&src_canon) {
        return Err(RustCoreError::InvalidName(
            "cannot copy or move a folder into itself".into(),
        ));
    }
    Ok(())
}

fn full_path(parent: &str, name: &str) -> String {
    format!("{}/{}", parent.trim_end_matches('/'), name)
}

fn to_entry(path: &Path) -> Result<FileEntry> {
    let md = fs::metadata(path).map_err(|e| RustCoreError::from_io(&path.display().to_string(), e))?;
    let is_dir = md.is_dir();
    let size = if is_dir { 0 } else { md.len() };
    let modified = md
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let name = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    Ok(FileEntry::new(name, path.display().to_string(), is_dir, size, modified))
}

/// Create a directory. Fails with AlreadyExists on duplicates.
pub fn create_folder(parent: &str, name: &str) -> Result<FileEntry> {
    validate_name(name)?;
    let path = full_path(parent, name);
    fs::create_dir(&path).map_err(|e| RustCoreError::from_io(&path, e))?;
    to_entry(Path::new(&path))
}

/// Create an empty file. Fails with AlreadyExists on duplicates.
pub fn create_file(parent: &str, name: &str) -> Result<FileEntry> {
    validate_name(name)?;
    let path = full_path(parent, name);
    let file = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&path)
        .map_err(|e| RustCoreError::from_io(&path, e))?;
    drop(file);
    to_entry(Path::new(&path))
}

/// Rename an entry inside `parent`. Fails on invalid name or duplicate.
pub fn rename_entry(parent: &str, old_name: &str, new_name: &str) -> Result<FileEntry> {
    validate_name(old_name)?;
    validate_name(new_name)?;
    let from = full_path(parent, old_name);
    let to = full_path(parent, new_name);
    if Path::new(&to).exists() {
        return Err(RustCoreError::AlreadyExists(to));
    }
    fs::rename(&from, &to).map_err(|e| RustCoreError::from_io(&from, e))?;
    to_entry(Path::new(&to))
}

/// Permanently delete a file or folder (recursively).
/// No recycle bin, no undo — callers must confirm with the user first.
pub fn delete_path(path: &str, is_dir: bool, token: &CancellationToken) -> Result<()> {
    token.check()?;
    if is_dir {
        remove_dir_recursive(Path::new(path), token)?;
    } else {
        fs::remove_file(path).map_err(|e| RustCoreError::from_io(path, e))?;
    }
    Ok(())
}

/// Recursive delete that honours cancellation between entries.
fn remove_dir_recursive(path: &Path, token: &CancellationToken) -> Result<()> {
    token.check()?;
    if !path.is_dir() {
        return fs::remove_file(path).map_err(|e| RustCoreError::from_io(&path.display().to_string(), e));
    }
    let read = fs::read_dir(path).map_err(|e| RustCoreError::from_io(&path.display().to_string(), e))?;
    for item in read {
        token.check()?;
        let Ok(entry) = item else { continue };
        let child = entry.path();
        // Do not follow symlinks out of the tree; just unlink them.
        let ft = entry.file_type().map_err(|e| {
            RustCoreError::from_io(&path.display().to_string(), e)
        })?;
        if ft.is_dir() && !ft.is_symlink() {
            remove_dir_recursive(&child, token)?;
        } else {
            fs::remove_file(&child)
                .or_else(|_| fs::remove_dir(&child))
                .map_err(|e| RustCoreError::from_io(&child.display().to_string(), e))?;
        }
    }
    fs::remove_dir(path).map_err(|e| RustCoreError::from_io(&path.display().to_string(), e))
}

/// Copy a file or folder tree to `dest_parent` under the same base name.
pub fn copy_path(
    source: &str,
    dest_parent: &str,
    token: &CancellationToken,
) -> Result<FileEntry> {
    let name = base_name(source)?;
    validate_name(&name)?;
    ensure_safe_destination(source, dest_parent)?;
    let dest = full_path(dest_parent, &name);
    if Path::new(&dest).exists() {
        return Err(RustCoreError::AlreadyExists(dest));
    }
    let src = Path::new(source);
    if src.is_dir() {
        copy_tree(src, Path::new(&dest), token)?;
    } else {
        token.check()?;
        fs::copy(src, &dest).map_err(|e| RustCoreError::from_io(source, e))?;
    }
    to_entry(Path::new(&dest))
}

fn copy_tree(src: &Path, dst: &Path, token: &CancellationToken) -> Result<()> {
    token.check()?;
    fs::create_dir_all(dst).map_err(|e| RustCoreError::from_io(&dst.display().to_string(), e))?;
    let read = fs::read_dir(src).map_err(|e| RustCoreError::from_io(&src.display().to_string(), e))?;
    for item in read {
        token.check()?;
        let entry = item.map_err(|e| RustCoreError::from_io(&src.display().to_string(), e))?;
        let child_src = entry.path();
        let child_dst = dst.join(entry.file_name());
        let ft = entry.file_type().map_err(|e| {
            RustCoreError::from_io(&child_src.display().to_string(), e)
        })?;
        if ft.is_dir() {
            copy_tree(&child_src, &child_dst, token)?;
        } else {
            fs::copy(&child_src, &child_dst)
                .map_err(|e| RustCoreError::from_io(&child_src.display().to_string(), e))?;
        }
    }
    Ok(())
}

/// Move: fast rename when possible, copy+delete across devices.
pub fn move_path(source: &str, dest_parent: &str, token: &CancellationToken) -> Result<FileEntry> {
    let name = base_name(source)?;
    validate_name(&name)?;
    ensure_safe_destination(source, dest_parent)?;
    let dest = full_path(dest_parent, &name);
    if Path::new(&dest).exists() {
        return Err(RustCoreError::AlreadyExists(dest));
    }
    match fs::rename(source, &dest) {
        Ok(()) => to_entry(Path::new(&dest)),
        Err(_) => {
            // Cross-device or otherwise non-renameable: copy then delete.
            let entry = copy_path(source, dest_parent, token)?;
            delete_path(source, entry.is_dir, token)?;
            Ok(entry)
        }
    }
}

fn base_name(path: &str) -> Result<String> {
    Path::new(path)
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .ok_or_else(|| RustCoreError::InvalidName(path.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir(name: &str) -> std::path::PathBuf {
        let mut p = std::env::temp_dir();
        p.push(format!(
            "fm_ops_test_{}_{}_{}_{}",
            name,
            std::process::id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos(),
            SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()
        ));
        fs::create_dir_all(&p).unwrap();
        p
    }

    fn token() -> CancellationToken {
        CancellationToken::new()
    }

    #[test]
    fn validates_names() {
        assert!(validate_name("ok.txt").is_ok());
        assert!(validate_name("").is_err());
        assert!(validate_name("..").is_err());
        assert!(validate_name("a/b").is_err());
        assert!(validate_name(" spaced ").is_err());
        assert!(validate_name("nul\0name").is_err());
    }

    #[test]
    fn creates_folder_and_file() {
        let dir = temp_dir("create");
        let f = create_folder(dir.to_str().unwrap(), "newdir").unwrap();
        assert!(f.is_dir);
        let f = create_file(dir.to_str().unwrap(), "new.txt").unwrap();
        assert!(!f.is_dir);
        assert_eq!(f.size, 0);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn duplicate_creation_fails() {
        let dir = temp_dir("dup");
        create_file(dir.to_str().unwrap(), "x.txt").unwrap();
        let err = create_file(dir.to_str().unwrap(), "x.txt").unwrap_err();
        assert!(matches!(err, RustCoreError::AlreadyExists(_)));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn rename_works_and_rejects_duplicates() {
        let dir = temp_dir("rename");
        create_file(dir.to_str().unwrap(), "old.txt").unwrap();
        create_file(dir.to_str().unwrap(), "taken.txt").unwrap();
        let e = rename_entry(dir.to_str().unwrap(), "old.txt", "new.txt").unwrap();
        assert_eq!(e.name, "new.txt");
        // "taken.txt" already exists, so this rename must fail.
        let err = rename_entry(dir.to_str().unwrap(), "new.txt", "taken.txt").unwrap_err();
        assert!(matches!(err, RustCoreError::AlreadyExists(_)));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn deletes_files_and_trees() {
        let dir = temp_dir("delete");
        let nested = dir.join("a").join("b");
        fs::create_dir_all(&nested).unwrap();
        fs::write(nested.join("deep.txt"), b"x").unwrap();

        let e = to_entry(&dir.join("a")).unwrap();
        delete_path(e.path.as_str(), true, &token()).unwrap();
        assert!(!dir.join("a").exists());

        let f = to_entry(&dir.join("a")).is_ok();
        assert!(!f);
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn delete_is_cancellable() {
        let dir = temp_dir("delcancel");
        for i in 0..50 {
            fs::write(dir.join(format!("f{i}")), b"x").unwrap();
        }
        let t = token();
        t.cancel();
        let err = delete_path(dir.to_str().unwrap(), false, &t).unwrap_err();
        assert!(matches!(err, RustCoreError::Cancelled));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn copy_and_move_files() {
        let src = temp_dir("copy_src");
        let dst = temp_dir("copy_dst");
        fs::write(src.join("doc.txt"), b"content").unwrap();

        let e = copy_path(src.join("doc.txt").to_str().unwrap(), dst.to_str().unwrap(), &token()).unwrap();
        assert_eq!(e.name, "doc.txt");
        assert_eq!(fs::read(dst.join("doc.txt")).unwrap(), b"content");

        // Remove the source copy so the move target is free.
        fs::remove_file(src.join("doc.txt")).unwrap();
        let e = move_path(dst.join("doc.txt").to_str().unwrap(), src.to_str().unwrap(), &token()).unwrap();
        assert_eq!(e.name, "doc.txt");
        assert!(!dst.join("doc.txt").exists());
        assert!(src.join("doc.txt").exists());

        // Duplicate destination is rejected.
        fs::write(dst.join("doc.txt"), b"dup").unwrap();
        let err = copy_path(src.join("doc.txt").to_str().unwrap(), dst.to_str().unwrap(), &token()).unwrap_err();
        assert!(matches!(err, RustCoreError::AlreadyExists(_)));

        fs::remove_dir_all(&src).unwrap();
        fs::remove_dir_all(&dst).unwrap();
    }

    #[test]
    fn rejects_long_and_control_character_names() {
        assert!(validate_name(&"a".repeat(256)).is_err());
        assert!(validate_name(&"a".repeat(255)).is_ok());
        assert!(validate_name("bad\nname").is_err());
    }

    #[test]
    fn rejects_copying_folder_into_itself() {
        let dir = temp_dir("selfcopy");
        let child = dir.join("child");
        fs::create_dir(&child).unwrap();
        let err = copy_path(
            dir.to_str().unwrap(),
            child.to_str().unwrap(),
            &token(),
        )
        .unwrap_err();
        assert!(matches!(err, RustCoreError::InvalidName(_)));
        fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn copy_tree_copies_nested_structure() {
        let src = temp_dir("tree_src");
        let dst = temp_dir("tree_dst");
        fs::create_dir_all(src.join("x/y")).unwrap();
        fs::write(src.join("x/y/z.txt"), b"z").unwrap();

        copy_path(src.join("x").to_str().unwrap(), dst.to_str().unwrap(), &token()).unwrap();
        assert_eq!(fs::read(dst.join("x/y/z.txt")).unwrap(), b"z");

        fs::remove_dir_all(&src).unwrap();
        fs::remove_dir_all(&dst).unwrap();
    }
}