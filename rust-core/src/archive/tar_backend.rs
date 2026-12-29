//! TAR and TAR.GZ backends using the `tar` and `flate2` crates.

use std::collections::HashSet;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::Path;

use crate::archive::extract::{ExtractContext, ExtractionReport};
use crate::archive::format::ConflictPolicy;
use crate::archive::gzip_backend;
use crate::archive::progress::OperationProgress;
use crate::archive::safety::{
    sanitize_relative_path, MAX_ARCHIVE_ENTRIES, MAX_SINGLE_EXTRACTED,
};
use crate::archive::ArchiveEntry;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

fn map_tar_error(err: impl std::fmt::Display) -> RustCoreError {
    RustCoreError::Archive(format!("tar: {err}"))
}

fn list_reader<R: Read>(reader: R, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let mut archive = tar::Archive::new(reader);
    let entries = archive.entries().map_err(map_tar_error)?;
    let mut out = Vec::new();
    let mut count = 0usize;
    for item in entries {
        if count % 128 == 0 {
            token.check()?;
        }
        let entry = item.map_err(map_tar_error)?;
        count += 1;
        if count > MAX_ARCHIVE_ENTRIES {
            return Err(RustCoreError::LimitReached);
        }
        let etype = entry.header().entry_type();
        if !(etype.is_file() || etype.is_dir()) {
            // Symlinks, hard links and special files are intentionally not
            // exposed as archive entries and never materialized.
            continue;
        }
        let path = entry.path().map_err(map_tar_error)?;
        let raw = path.to_string_lossy();
        let trimmed = raw.trim_end_matches('/');
        if trimmed.is_empty() || trimmed == "." {
            continue;
        }
        let clean = sanitize_relative_path(trimmed)?;
        let is_dir = etype.is_dir() || raw.ends_with('/');
        let size = if is_dir { 0 } else { entry.size() };
        let modified = entry.header().mtime().unwrap_or(0) as i64;
        out.push(ArchiveEntry {
            name: clean,
            is_dir,
            size,
            modified,
        });
    }
    Ok(out)
}

pub fn list_tar(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    list_reader(BufReader::new(file), token)
}

pub fn list_tar_gz(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let decoder = gzip_backend::open_decoder(path)?;
    list_reader(decoder, token)
}

fn extract_reader<R: Read>(
    reader: R,
    dest: &Path,
    policy: ConflictPolicy,
    filter: Option<&HashSet<String>>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let mut archive = tar::Archive::new(reader);
    let entries = archive.entries().map_err(map_tar_error)?;
    let mut ctx = ExtractContext::new(dest, policy, filter, token, progress);
    let mut count = 0usize;

    for item in entries {
        token.check()?;
        let mut entry = item.map_err(map_tar_error)?;
        count += 1;
        if count > MAX_ARCHIVE_ENTRIES {
            return Err(RustCoreError::LimitReached);
        }
        let etype = entry.header().entry_type();
        let path = entry.path().map_err(map_tar_error)?;
        let raw = path.to_string_lossy().into_owned();
        let trimmed = raw.trim_end_matches('/');
        if trimmed.is_empty() || trimmed == "." {
            continue;
        }
        let clean = sanitize_relative_path(trimmed)?;
        if !ctx.selected(&clean) {
            continue;
        }
        if !(etype.is_file() || etype.is_dir()) {
            ctx.report.skipped += 1;
            continue;
        }
        if etype.is_dir() || raw.ends_with('/') {
            ctx.prepare_dir(&clean)?;
            continue;
        }
        let declared = entry.size();
        if declared > MAX_SINGLE_EXTRACTED {
            return Err(RustCoreError::LimitReached);
        }
        let Some((staged, mut out)) = ctx.prepare_file(&clean, declared)? else {
            ctx.advance_progress(&clean);
            continue;
        };
        let written = ctx.copy_into(&mut entry, &mut out, declared)?;
        drop(out);
        ctx.commit_file(staged, written, &clean)?;
    }
    Ok(ctx.report)
}

pub fn extract_tar(
    path: &str,
    dest: &Path,
    policy: ConflictPolicy,
    filter: Option<&HashSet<String>>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    extract_reader(BufReader::new(file), dest, policy, filter, token, progress)
}

pub fn extract_tar_gz(
    path: &str,
    dest: &Path,
    policy: ConflictPolicy,
    filter: Option<&HashSet<String>>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let decoder = gzip_backend::open_decoder(path)?;
    extract_reader(decoder, dest, policy, filter, token, progress)
}
