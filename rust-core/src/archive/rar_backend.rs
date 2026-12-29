//! RAR4/RAR5 extraction backend via `unrar-rs` (extraction only).
//! RAR creation is intentionally unsupported for licensing reasons.

use std::collections::HashSet;
use std::fs::File;
use std::io::{self, Write};
use std::num::NonZeroUsize;
use std::path::Path;
use std::time::UNIX_EPOCH;

use unrar_rs::{DecodeMode, MemberInfo, RarArchive, RarError};

use crate::archive::extract::{ExtractContext, ExtractionReport};
use crate::archive::format::ConflictPolicy;
use crate::archive::progress::OperationProgress;
use crate::archive::safety::{
    sanitize_relative_path, MAX_ARCHIVE_ENTRIES, MAX_SINGLE_EXTRACTED, MAX_TOTAL_EXTRACTED,
};
use crate::archive::ArchiveEntry;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

fn map_rar_error(err: RarError) -> RustCoreError {
    match err {
        RarError::EncryptedArchive
        | RarError::EncryptedMember { .. }
        | RarError::InvalidPassword
        | RarError::WrongPassword { .. } => {
            RustCoreError::PasswordProtected("encrypted RAR archive".into())
        }
        RarError::Io(e) => RustCoreError::Io(format!("rar: {e}")),
        other => RustCoreError::Archive(format!("rar: {other}")),
    }
}

fn unix_seconds(time: Option<std::time::SystemTime>) -> i64 {
    time.and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

pub fn list(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    let archive = RarArchive::open(file).map_err(map_rar_error)?;
    if archive.len() > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    let mut out = Vec::with_capacity(archive.len().min(1024));
    for (idx, member) in archive.entries().enumerate() {
        if idx % 128 == 0 {
            token.check()?;
        }
        if member.is_symlink || member.is_hardlink || member.is_file_copy {
            continue;
        }
        let raw = member.name.trim_end_matches('/');
        if raw.is_empty() || raw == "." {
            continue;
        }
        let clean = sanitize_relative_path(raw)?;
        let is_dir = member.is_directory;
        out.push(ArchiveEntry {
            name: clean,
            is_dir,
            size: if is_dir {
                0
            } else {
                member.unpacked_size.unwrap_or(0)
            },
            modified: unix_seconds(member.mtime),
        });
    }
    Ok(out)
}

struct BoundedSink<'a, W: Write + ?Sized> {
    inner: &'a mut W,
    token: &'a CancellationToken,
    progress: &'a OperationProgress,
    bytes: u64,
    hard_limit: u64,
    committed_before: u64,
    failure: Option<&'static str>,
}

impl<'a, W: Write + ?Sized> Write for BoundedSink<'a, W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self.token.is_cancelled() {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"));
        }
        let n = buf.len() as u64;
        let next = self.bytes.saturating_add(n);
        if next > MAX_SINGLE_EXTRACTED || next > self.hard_limit {
            self.failure = Some("file exceeds declared or maximum size");
            return Err(io::Error::new(io::ErrorKind::InvalidData, "size limit"));
        }
        if self.committed_before.saturating_add(next) > MAX_TOTAL_EXTRACTED {
            self.failure = Some("archive exceeds maximum extracted size");
            return Err(io::Error::new(io::ErrorKind::InvalidData, "total limit"));
        }
        self.inner.write_all(buf)?;
        self.bytes = next;
        self.progress.add_bytes(n);
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

pub fn extract(
    path: &str,
    dest: &Path,
    policy: ConflictPolicy,
    filter: Option<&HashSet<String>>,
    password: Option<&str>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    let mut archive = RarArchive::open(file).map_err(map_rar_error)?;
    if archive.len() > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    // Serial, single-threaded, inline hashing: no extra decode threads and
    // bounded memory on mobile.
    archive.set_decode_mode(DecodeMode::Serial);
    archive.set_max_decode_threads(NonZeroUsize::new(1));
    archive.set_inline_hashing(true);
    if let Some(pw) = password {
        archive.set_password(pw.to_string());
    }

    let members: Vec<MemberInfo> = archive.entries().collect();
    let mut ctx = ExtractContext::new(dest, policy, filter, token, progress);
    let committed_before = |ctx: &ExtractContext<'_>| -> u64 {
        // Only used to pre-check the running total inside the streaming sink.
        // The authoritative total check is performed again in commit_file.
        ctx.report.bytes_written
    };

    for (i, meta) in members.iter().enumerate() {
        token.check()?;
        let raw = meta.name.trim_end_matches('/');
        if raw.is_empty() || raw == "." {
            let _ = archive.by_index(i).and_then(|e| e.skip());
            continue;
        }
        let clean = sanitize_relative_path(raw)?;
        let selected = ctx.selected(&clean);
        let is_link = meta.is_symlink || meta.is_hardlink || meta.is_file_copy;

        if is_link {
            if selected && !meta.is_directory {
                ctx.report.skipped += 1;
            }
            let entry = archive.by_index(i).map_err(map_rar_error)?;
            entry.skip().map_err(map_rar_error)?;
            continue;
        }

        if !selected {
            let entry = archive.by_index(i).map_err(map_rar_error)?;
            entry.skip().map_err(map_rar_error)?;
            continue;
        }

        if meta.is_directory {
            ctx.prepare_dir(&clean)?;
            let entry = archive.by_index(i).map_err(map_rar_error)?;
            entry.skip().map_err(map_rar_error)?;
            continue;
        }

        let declared = meta.unpacked_size.unwrap_or(0);
        if declared > MAX_SINGLE_EXTRACTED {
            return Err(RustCoreError::LimitReached);
        }
        let Some((staged, mut out)) = ctx.prepare_file(&clean, declared)? else {
            ctx.advance_progress(&clean);
            let entry = archive.by_index(i).map_err(map_rar_error)?;
            entry.skip().map_err(map_rar_error)?;
            continue;
        };

        let before = committed_before(&ctx);
        let entry = archive.by_index(i).map_err(map_rar_error)?;
        let copy_result = {
            let mut sink = BoundedSink {
                inner: &mut out,
                token,
                progress,
                bytes: 0,
                hard_limit: if declared > 0 {
                    declared
                } else {
                    MAX_SINGLE_EXTRACTED
                },
                committed_before: before,
                failure: None,
            };
            let res = entry.copy_to(&mut sink);
            let bytes = sink.bytes;
            let failure = sink.failure;
            (res, bytes, failure)
        };
        drop(out);
        let (res, written, failure) = copy_result;
        if token.is_cancelled() {
            return Err(RustCoreError::cancelled());
        }
        if let Some(reason) = failure {
            return Err(RustCoreError::Archive(reason.into()));
        }
        res.map_err(map_rar_error)?;
        ctx.commit_file(staged, written, &clean)?;
    }
    Ok(ctx.report)
}
