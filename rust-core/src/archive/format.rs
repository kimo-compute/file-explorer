//! Archive format detection and user-selectable creation/compression options.

use std::fs::File;
use std::io::Read;
use std::path::Path;

use crate::errors::{Result, RustCoreError};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ArchiveFormat {
    Zip,
    Tar,
    TarGz,
    Rar,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ArchiveCompression {
    /// Speed first: ZIP/gzip level 1.
    Fast,
    /// Balanced: level 6.
    Balanced,
    /// Smallest output: level 9.
    Best,
}

impl ArchiveCompression {
    pub fn zip_level(self) -> i64 {
        match self {
            ArchiveCompression::Fast => 1,
            ArchiveCompression::Balanced => 6,
            ArchiveCompression::Best => 9,
        }
    }

    pub fn gzip_level(self) -> u32 {
        match self {
            ArchiveCompression::Fast => 1,
            ArchiveCompression::Balanced => 6,
            ArchiveCompression::Best => 9,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConflictPolicy {
    /// Fail instead of silently overwriting.
    Fail,
    Overwrite,
    Skip,
    /// Keep both by generating a unique name such as "file (1).txt".
    Rename,
}

/// Detect by magic signature first, then by extension for legacy TAR files.
pub fn detect_format(path: &str) -> Result<ArchiveFormat> {
    let mut file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    let mut buf = [0u8; 512];
    let n = file.read(&mut buf).map_err(|e| RustCoreError::from_io(path, e))?;
    let head = &buf[..n];

    if head.len() >= 8 && &head[..8] == b"Rar!\x1a\x07\x01\x00" {
        return Ok(ArchiveFormat::Rar);
    }
    if head.len() >= 7 && &head[..7] == b"Rar!\x1a\x07\x00" {
        return Ok(ArchiveFormat::Rar);
    }
    if head.len() >= 4
        && (head.starts_with(b"PK\x03\x04")
            || head.starts_with(b"PK\x05\x06")
            || head.starts_with(b"PK\x07\x08"))
    {
        return Ok(ArchiveFormat::Zip);
    }
    if head.len() >= 2 && head[0] == 0x1f && head[1] == 0x8b {
        return Ok(ArchiveFormat::TarGz);
    }
    if head.len() >= 262 && &head[257..262] == b"ustar" {
        return Ok(ArchiveFormat::Tar);
    }

    let lower = Path::new(path)
        .file_name()
        .map(|n| n.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    if lower.ends_with(".tar.gz") || lower.ends_with(".tgz") {
        return Ok(ArchiveFormat::TarGz);
    }
    if lower.ends_with(".tar") {
        return Ok(ArchiveFormat::Tar);
    }
    if lower.ends_with(".zip") {
        return Ok(ArchiveFormat::Zip);
    }
    if lower.ends_with(".rar") {
        return Ok(ArchiveFormat::Rar);
    }
    Err(RustCoreError::Archive(format!(
        "unrecognized archive format: {path}"
    )))
}

pub fn format_label(format: ArchiveFormat) -> &'static str {
    match format {
        ArchiveFormat::Zip => "ZIP",
        ArchiveFormat::Tar => "TAR",
        ArchiveFormat::TarGz => "TAR.GZ",
        ArchiveFormat::Rar => "RAR",
    }
}
