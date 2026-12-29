//! ZIP backend: listing and extraction via the `zip` crate.

use std::collections::HashSet;
use std::fs::File;

use crate::archive::extract::{ExtractContext, ExtractionReport};
use crate::archive::format::ConflictPolicy;
use crate::archive::progress::OperationProgress;
use crate::archive::safety::{
    sanitize_relative_path, MAX_ARCHIVE_ENTRIES, MAX_SINGLE_EXTRACTED,
};
use crate::archive::ArchiveEntry;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

fn map_zip_error(err: zip::result::ZipError) -> RustCoreError {
    match err {
        zip::result::ZipError::Io(e) => {
            RustCoreError::Io(format!("zip: {e}"))
        }
        zip::result::ZipError::InvalidPassword => {
            RustCoreError::PasswordProtected("encrypted ZIP archive".into())
        }
        other => RustCoreError::Archive(other.to_string()),
    }
}

fn is_encrypted_error_text(msg: &str) -> bool {
    let lower = msg.to_ascii_lowercase();
    lower.contains("password") || lower.contains("encrypt")
}

pub fn list(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    let mut archive = zip::ZipArchive::new(file).map_err(map_zip_error)?;
    if archive.len() > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    let mut entries = Vec::with_capacity(archive.len().min(1024));
    for i in 0..archive.len() {
        if i % 128 == 0 {
            token.check()?;
        }
        let file = archive.by_index(i).map_err(map_zip_error)?;
        if file.encrypted() {
            return Err(RustCoreError::PasswordProtected(
                "encrypted ZIP archive".into(),
            ));
        }
        let raw_name = file.name().map_err(map_zip_error)?;
        let raw_name = raw_name.as_ref();
        if raw_name.ends_with('/') || file.is_dir() {
            let clean = sanitize_relative_path(raw_name.trim_end_matches('/'))?;
            entries.push(ArchiveEntry {
                name: clean,
                is_dir: true,
                size: 0,
                modified: 0,
            });
        } else {
            let clean = sanitize_relative_path(raw_name)?;
            entries.push(ArchiveEntry {
                name: clean,
                is_dir: false,
                size: file.size(),
                modified: 0,
            });
        }
    }
    Ok(entries)
}

pub fn extract(
    path: &str,
    dest: &std::path::Path,
    policy: ConflictPolicy,
    filter: Option<&HashSet<String>>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    let mut archive = zip::ZipArchive::new(file).map_err(map_zip_error)?;
    if archive.len() > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    let mut ctx = ExtractContext::new(dest, policy, filter, token, progress);

    for i in 0..archive.len() {
        token.check()?;
        let mut file = archive.by_index(i).map_err(|e| {
            let mapped = map_zip_error(e);
            if matches!(mapped, RustCoreError::Archive(ref s) if is_encrypted_error_text(s)) {
                RustCoreError::PasswordProtected("encrypted ZIP archive".into())
            } else {
                mapped
            }
        })?;
        if file.encrypted() {
            return Err(RustCoreError::PasswordProtected(
                "encrypted ZIP archive".into(),
            ));
        }
        let raw_name = file.name().map_err(map_zip_error)?.into_owned();
        let is_dir = raw_name.ends_with('/') || file.is_dir();
        let clean = if is_dir {
            sanitize_relative_path(raw_name.trim_end_matches('/'))?
        } else {
            sanitize_relative_path(&raw_name)?
        };
        if let Some(mode) = file.unix_mode() {
            // Never materialize symbolic links from archives.
            if (mode & 0o170000) == 0o120000 {
                if ctx.selected(&clean) {
                    ctx.record_skipped(&clean);
                }
                continue;
            }
        }
        if !ctx.selected(&clean) {
            continue;
        }
        if is_dir {
            ctx.prepare_dir(&clean)?;
            continue;
        }
        let declared = file.size();
        if declared > MAX_SINGLE_EXTRACTED {
            return Err(RustCoreError::LimitReached);
        }
        let Some((staged, mut out)) = ctx.prepare_file(&clean, declared)? else {
            ctx.advance_progress(&clean);
            continue;
        };
        let written = ctx.copy_into(&mut file, &mut out, declared)?;
        drop(out);
        ctx.commit_file(staged, written, &clean)?;
    }
    Ok(ctx.report)
}

pub fn store_candidate(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    let ext = lower.rsplit('.').next().unwrap_or("");
    matches!(
        ext,
        "jpg" | "jpeg" | "png" | "webp" | "gif" | "heic" | "heif" | "avif"
            | "mp4" | "m4v" | "mkv" | "mov" | "avi" | "webm" | "3gp"
            | "zip" | "rar" | "7z" | "gz" | "tgz" | "bz2" | "xz" | "zst"
            | "apk" | "jar" | "docx" | "xlsx" | "pptx" | "mp3" | "flac" | "ogg" | "opus"
    )
}
