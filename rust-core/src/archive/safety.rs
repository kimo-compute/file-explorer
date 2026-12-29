//! Archive path confinement, resource limits, storage checks and staged writes.

use std::ffi::CString;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use crate::errors::{Result, RustCoreError};

pub const MAX_ARCHIVE_ENTRIES: usize = 100_000;
/// Hard ceiling for one extraction operation (8 GiB).
pub const MAX_TOTAL_EXTRACTED: u64 = 8 * 1024 * 1024 * 1024;
/// Hard ceiling for one extracted file (4 GiB).
pub const MAX_SINGLE_EXTRACTED: u64 = 4 * 1024 * 1024 * 1024;
pub const MAX_NAME_BYTES: usize = 4096;

static TEMP_SEQ: AtomicU64 = AtomicU64::new(0);

/// Reject absolute paths, parent traversal, NUL bytes and drive prefixes.
/// Returns a normalized `/`-separated relative path.
pub fn sanitize_relative_path(raw: &str) -> Result<String> {
    if raw.is_empty() || raw.len() > MAX_NAME_BYTES || raw.contains('\0') {
        return Err(RustCoreError::UnsafeArchive("invalid entry name".into()));
    }
    let normalized = raw.replace('\\', "/");
    if normalized.starts_with('/') {
        return Err(RustCoreError::UnsafeArchive(format!(
            "absolute path in archive: {raw}"
        )));
    }
    let bytes = normalized.as_bytes();
    if bytes.len() >= 2 && bytes[1] == b':' {
        return Err(RustCoreError::UnsafeArchive(format!(
            "drive-qualified path in archive: {raw}"
        )));
    }
    let mut parts: Vec<&str> = Vec::new();
    for component in normalized.split('/') {
        match component {
            "" | "." => continue,
            ".." => {
                return Err(RustCoreError::UnsafeArchive(format!(
                    "path traversal in archive: {raw}"
                )));
            }
            c => {
                if c.chars().any(|ch| ch == '\0') {
                    return Err(RustCoreError::UnsafeArchive(
                        "NUL byte in archive entry".into(),
                    ));
                }
                parts.push(c);
            }
        }
    }
    if parts.is_empty() {
        return Err(RustCoreError::UnsafeArchive(format!(
            "empty archive entry path: {raw}"
        )));
    }
    Ok(parts.join("/"))
}

/// Resolve a sanitized relative name under `dest` without ever traversing a
/// symlink that already exists at any component.
pub fn safe_target(dest: &Path, rel: &str) -> Result<PathBuf> {
    let clean = sanitize_relative_path(rel)?;
    let mut current = dest.to_path_buf();
    for component in clean.split('/') {
        current.push(component);
        match fs::symlink_metadata(&current) {
            Ok(md) => {
                if md.file_type().is_symlink() {
                    return Err(RustCoreError::UnsafeArchive(format!(
                        "refusing to extract through symlink: {}",
                        current.display()
                    )));
                }
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(RustCoreError::from_io(&current.display().to_string(), e)),
        }
    }
    Ok(current)
}

pub fn ensure_dir(path: &Path) -> Result<()> {
    match fs::symlink_metadata(path) {
        Ok(md) if md.file_type().is_symlink() => {
            Err(RustCoreError::UnsafeArchive(format!(
                "refusing to use symlink as directory: {}",
                path.display()
            )))
        }
        Ok(md) if md.is_dir() => Ok(()),
        Ok(_) => Err(RustCoreError::AlreadyExists(path.display().to_string())),
        Err(e) if e.kind() == io::ErrorKind::NotFound => {
            fs::create_dir_all(path)
                .map_err(|e| RustCoreError::from_io(&path.display().to_string(), e))
        }
        Err(e) => Err(RustCoreError::from_io(&path.display().to_string(), e)),
    }
}

/// Check free space on Android/Linux before starting extraction.
pub fn ensure_available_space(dest: &Path, needed: u64) -> Result<()> {
    #[cfg(unix)]
    {
        use std::os::unix::ffi::OsStrExt;
        let c_path = CString::new(dest.as_os_str().as_bytes()).map_err(|_| {
            RustCoreError::Io(format!("invalid destination path: {}", dest.display()))
        })?;
        let mut stat: libc::statvfs = unsafe { std::mem::zeroed() };
        let rc = unsafe { libc::statvfs(c_path.as_ptr(), &mut stat) };
        if rc == 0 {
            let available = (stat.f_bavail as u64).saturating_mul(stat.f_frsize as u64);
            // Keep a small reserve so the device is never filled completely.
            let reserve = 4 * 1024 * 1024u64;
            if needed.saturating_add(reserve) > available {
                return Err(RustCoreError::Archive(format!(
                    "not enough free space: need {} bytes, {} available",
                    needed, available
                )));
            }
        }
    }
    #[cfg(not(unix))]
    let _ = (dest, needed);
    Ok(())
}

/// Temporary file in the same directory as its final destination.
pub struct StagedFile {
    pub temp_path: PathBuf,
    pub final_path: PathBuf,
    pub overwrite: bool,
    committed: bool,
}

impl StagedFile {
    pub fn new(final_path: PathBuf, overwrite: bool) -> Result<(Self, File)> {
        let parent = final_path
            .parent()
            .ok_or_else(|| RustCoreError::InvalidName(final_path.display().to_string()))?;
        ensure_dir(parent)?;
        let name = final_path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "file".into());
        let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let temp_path = parent.join(format!(
            ".{}.fm-{}-{}.tmp",
            name,
            std::process::id(),
            seq
        ));
        let file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&temp_path)
            .map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
        Ok((
            Self {
                temp_path,
                final_path,
                overwrite,
                committed: false,
            },
            file,
        ))
    }

    pub fn commit(mut self) -> Result<()> {
        if !self.overwrite {
            match fs::symlink_metadata(&self.final_path) {
                Ok(_) => {
                    return Err(RustCoreError::AlreadyExists(
                        self.final_path.display().to_string(),
                    ));
                }
                Err(e) if e.kind() == io::ErrorKind::NotFound => {}
                Err(e) => {
                    return Err(RustCoreError::from_io(
                        &self.final_path.display().to_string(),
                        e,
                    ));
                }
            }
        } else if let Ok(md) = fs::symlink_metadata(&self.final_path) {
            if md.is_dir() && !md.file_type().is_symlink() {
                return Err(RustCoreError::AlreadyExists(format!(
                    "destination is a folder: {}",
                    self.final_path.display()
                )));
            }
        }
        fs::rename(&self.temp_path, &self.final_path).map_err(|e| {
            RustCoreError::from_io(&self.final_path.display().to_string(), e)
        })?;
        self.committed = true;
        Ok(())
    }
}

impl Drop for StagedFile {
    fn drop(&mut self) {
        if !self.committed {
            let _ = fs::remove_file(&self.temp_path);
        }
    }
}

/// Build a unique temp archive path next to `dest`.
pub fn temp_archive_path(dest: &Path) -> Result<PathBuf> {
    let parent = dest
        .parent()
        .ok_or_else(|| RustCoreError::InvalidName(dest.display().to_string()))?;
    let name = dest
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "archive".into());
    let seq = TEMP_SEQ.fetch_add(1, Ordering::Relaxed);
    Ok(parent.join(format!(".{}.fm-{}-{}.tmp", name, std::process::id(), seq)))
}

/// Remove a temp file on failure.
pub struct TempCleanup {
    pub path: PathBuf,
    keep: bool,
}

impl TempCleanup {
    pub fn new(path: PathBuf) -> Self {
        Self { path, keep: false }
    }
    pub fn keep(mut self) {
        self.keep = true;
    }
}

impl Drop for TempCleanup {
    fn drop(&mut self) {
        if !self.keep {
            let _ = fs::remove_file(&self.path);
        }
    }
}
