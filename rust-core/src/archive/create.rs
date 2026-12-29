//! Streaming archive creation for ZIP, TAR and TAR.GZ.
//! Sources are walked without following symlinks; the archive is written to a
//! temporary sibling file and renamed into place only after a clean finish.

use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Write};
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use tar::{Builder as TarBuilder, EntryType, Header};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

use crate::archive::format::{ArchiveCompression, ArchiveFormat};
use crate::archive::progress::OperationProgress;
use crate::archive::gzip_backend;
use crate::archive::safety::{temp_archive_path, TempCleanup, MAX_ARCHIVE_ENTRIES};
use crate::archive::zip_backend::store_candidate;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

fn validate_archive_component(name: &str) -> Result<()> {
    if name.is_empty()
        || name == "."
        || name == ".."
        || name.contains('/')
        || name.contains('\0')
        || name.contains('\\')
    {
        return Err(RustCoreError::InvalidName(format!(
            "cannot archive item with unsafe name: {name}"
        )));
    }
    Ok(())
}

struct WalkedEntry {
    fs_path: PathBuf,
    archive_path: String,
    is_dir: bool,
    size: u64,
    modified: i64,
}

fn walk_sources<F>(sources: &[String], token: &CancellationToken, mut on_entry: F) -> Result<()>
where
    F: FnMut(WalkedEntry) -> Result<()>,
{
    let mut count = 0usize;
    for source in sources {
        token.check()?;
        let path = Path::new(source);
        let name = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .ok_or_else(|| RustCoreError::InvalidName(source.clone()))?;
        validate_archive_component(&name)?;
        let md = fs::symlink_metadata(path)
            .map_err(|e| RustCoreError::from_io(source, e))?;
        if md.file_type().is_symlink() {
            continue;
        }
        walk_entry(path, &name, 0, token, &mut on_entry, &mut count)?;
    }
    Ok(())
}

fn walk_entry<F>(
    fs_path: &Path,
    archive_path: &str,
    depth: usize,
    token: &CancellationToken,
    on_entry: &mut F,
    count: &mut usize,
) -> Result<()>
where
    F: FnMut(WalkedEntry) -> Result<()>,
{
    token.check()?;
    *count += 1;
    if *count > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    if depth > 256 {
        return Err(RustCoreError::LimitReached);
    }
    let md = fs::symlink_metadata(fs_path)
        .map_err(|e| RustCoreError::from_io(&fs_path.display().to_string(), e))?;
    if md.file_type().is_symlink() || !(md.is_dir() || md.is_file()) {
        return Ok(());
    }
    let modified = md
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    if md.is_dir() {
        on_entry(WalkedEntry {
            fs_path: fs_path.to_path_buf(),
            archive_path: archive_path.to_string(),
            is_dir: true,
            size: 0,
            modified,
        })?;
        let read = fs::read_dir(fs_path)
            .map_err(|e| RustCoreError::from_io(&fs_path.display().to_string(), e))?;
        let mut children: Vec<String> = Vec::new();
        for item in read {
            let Ok(entry) = item else { continue };
            let name = entry.file_name().to_string_lossy().into_owned();
            if name.is_empty() || name.contains('/') || name.contains('\\') {
                continue;
            }
            children.push(name);
        }
        children.sort();
        for name in children {
            token.check()?;
            let child_fs = fs_path.join(&name);
            let child_arc = format!("{archive_path}/{name}");
            walk_entry(&child_fs, &child_arc, depth + 1, token, on_entry, count)?;
        }
    } else {
        on_entry(WalkedEntry {
            fs_path: fs_path.to_path_buf(),
            archive_path: archive_path.to_string(),
            is_dir: false,
            size: md.len(),
            modified,
        })?;
    }
    Ok(())
}

struct CountingReader<'a, R: Read> {
    inner: R,
    token: &'a CancellationToken,
    progress: &'a OperationProgress,
}

impl<'a, R: Read> Read for CountingReader<'a, R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.token.is_cancelled() {
            return Err(io::Error::new(io::ErrorKind::Other, "cancelled"));
        }
        let n = self.inner.read(buf)?;
        if n > 0 {
            self.progress.add_bytes(n as u64);
        }
        Ok(n)
    }
}

fn map_copy_error(path: &str, err: io::Error, token: &CancellationToken) -> RustCoreError {
    if token.is_cancelled() || err.kind() == io::ErrorKind::Other && err.to_string() == "cancelled" {
        RustCoreError::cancelled()
    } else {
        RustCoreError::from_io(path, err)
    }
}

fn create_zip(
    temp_path: &Path,
    sources: &[String],
    compression: ArchiveCompression,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<()> {
    let file = File::create(temp_path).map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
    let mut zip = ZipWriter::new(BufWriter::new(file));
    let mut seen: HashSet<String> = HashSet::new();
    let level = compression.zip_level();

    walk_sources(sources, token, |entry| {
        token.check()?;
        if !seen.insert(entry.archive_path.clone()) {
            return Err(RustCoreError::AlreadyExists(entry.archive_path));
        }
        if entry.is_dir {
            let opts = SimpleFileOptions::default().unix_permissions(0o755);
            zip.add_directory(format!("{}/", entry.archive_path), opts)
                .map_err(|e| RustCoreError::Archive(e.to_string()))?;
        } else {
            let opts = if store_candidate(&entry.archive_path) {
                SimpleFileOptions::default()
                    .compression_method(CompressionMethod::Stored)
                    .large_file(entry.size > u32::MAX as u64)
                    .unix_permissions(0o644)
            } else {
                SimpleFileOptions::default()
                    .compression_method(CompressionMethod::Deflated)
                    .compression_level(Some(level))
                    .large_file(entry.size > u32::MAX as u64)
                    .unix_permissions(0o644)
            };
            zip.start_file(entry.archive_path.clone(), opts)
                .map_err(|e| RustCoreError::Archive(e.to_string()))?;
            progress.set_current(entry.archive_path.clone());
            let mut src = File::open(&entry.fs_path)
                .map_err(|e| RustCoreError::from_io(&entry.fs_path.display().to_string(), e))?;
            let mut reader = CountingReader {
                inner: &mut src,
                token,
                progress,
            };
            io::copy(&mut reader, &mut zip).map_err(|e| map_copy_error(&entry.fs_path.display().to_string(), e, token))?;
            progress.advance_file();
        }
        Ok(())
    })?;

    let mut writer = zip
        .finish()
        .map_err(|e| RustCoreError::Archive(e.to_string()))?;
    writer
        .flush()
        .map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
    Ok(())
}

fn create_tar_stream<W: Write>(
    writer: W,
    sources: &[String],
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<W> {
    let mut builder = TarBuilder::new(writer);
    let mut seen: HashSet<String> = HashSet::new();

    walk_sources(sources, token, |entry| {
        token.check()?;
        if !seen.insert(entry.archive_path.clone()) {
            return Err(RustCoreError::AlreadyExists(entry.archive_path));
        }
        let mut header = Header::new_gnu();
        if entry.is_dir {
            header.set_entry_type(EntryType::Directory);
            header.set_size(0);
            header.set_mode(0o755);
            header.set_mtime(entry.modified.max(0) as u64);
            builder
                .append_data(&mut header, format!("{}/", entry.archive_path), io::empty())
                .map_err(|e| map_copy_error(&entry.archive_path, e, token))?;
        } else {
            header.set_entry_type(EntryType::Regular);
            header.set_size(entry.size);
            header.set_mode(0o644);
            header.set_mtime(entry.modified.max(0) as u64);
            progress.set_current(entry.archive_path.clone());
            let src = File::open(&entry.fs_path)
                .map_err(|e| RustCoreError::from_io(&entry.fs_path.display().to_string(), e))?;
            let mut reader = CountingReader {
                inner: src,
                token,
                progress,
            };
            builder
                .append_data(&mut header, &entry.archive_path, &mut reader)
                .map_err(|e| map_copy_error(&entry.archive_path, e, token))?;
            progress.advance_file();
        }
        Ok(())
    })?;

    builder
        .into_inner()
        .map_err(|e| RustCoreError::from_io("archive", e))
}

fn create_tar(
    temp_path: &Path,
    sources: &[String],
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<()> {
    let file = File::create(temp_path).map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
    let mut inner = create_tar_stream(BufWriter::new(file), sources, token, progress)?;
    inner.flush().map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
    Ok(())
}

fn create_tar_gz(
    temp_path: &Path,
    sources: &[String],
    compression: ArchiveCompression,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<()> {
    let encoder = gzip_backend::create_encoder(&temp_path.display().to_string(), compression)?;
    let encoder = create_tar_stream(encoder, sources, token, progress)?;
    let mut writer = encoder
        .finish()
        .map_err(|e| RustCoreError::Archive(format!("gzip finish failed: {e}")))?;
    writer.flush().map_err(|e| RustCoreError::from_io(&temp_path.display().to_string(), e))?;
    Ok(())
}

pub fn create_archive_internal(
    archive_path: &str,
    sources: Vec<String>,
    format: ArchiveFormat,
    compression: ArchiveCompression,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<()> {
    if format == ArchiveFormat::Rar {
        return Err(RustCoreError::Archive(
            "RAR archive creation is not supported".into(),
        ));
    }
    if sources.is_empty() {
        return Err(RustCoreError::InvalidName("no items selected".into()));
    }
    let target = Path::new(archive_path);
    let parent = target
        .parent()
        .ok_or_else(|| RustCoreError::InvalidName(archive_path.to_string()))?;
    if !parent.is_dir() {
        return Err(RustCoreError::NotADirectory(parent.display().to_string()));
    }
    let name = target
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .ok_or_else(|| RustCoreError::InvalidName(archive_path.to_string()))?;
    crate::operations::validate_name(&name)?;
    if fs::symlink_metadata(target).is_ok() {
        return Err(RustCoreError::AlreadyExists(archive_path.to_string()));
    }

    // Prepass: progress totals and early limit check.
    let mut total_files = 0u64;
    let mut total_bytes = 0u64;
    walk_sources(&sources, token, |entry| {
        if !entry.is_dir {
            total_files += 1;
            total_bytes = total_bytes.saturating_add(entry.size);
        }
        Ok(())
    })?;
    progress.set_total(total_files);
    progress.set_bytes_total(total_bytes);

    let temp_path = temp_archive_path(target)?;
    let cleanup = TempCleanup::new(temp_path.clone());
    let result = match format {
        ArchiveFormat::Zip => create_zip(&temp_path, &sources, compression, token, progress),
        ArchiveFormat::Tar => create_tar(&temp_path, &sources, token, progress),
        ArchiveFormat::TarGz => {
            create_tar_gz(&temp_path, &sources, compression, token, progress)
        }
        ArchiveFormat::Rar => unreachable!(),
    };
    result?;
    fs::rename(&temp_path, target).map_err(|e| {
        RustCoreError::from_io(archive_path, e)
    })?;
    cleanup.keep();
    Ok(())
}
