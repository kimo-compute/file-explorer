//! Archive support: format detection, safe listing, streaming creation and
//! extraction, progress and cancellation. All archive-library-specific code
//! stays behind this module's small API surface.

pub mod create;
pub mod extract;
pub mod format;
pub mod gzip_backend;
pub mod progress;
pub mod rar_backend;
pub mod safety;
pub mod tar_backend;
pub mod zip_backend;

use crate::cancellation::CancellationToken;
use crate::errors::Result;

pub use format::{ArchiveCompression, ArchiveFormat, ConflictPolicy};
pub use progress::{OperationProgress, ProgressSnapshot};
pub use extract::ExtractionReport;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ArchiveEntry {
    /// Normalized path relative to the archive root.
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    pub modified: i64,
}

pub fn detect(path: &str) -> Result<ArchiveFormat> {
    format::detect_format(path)
}

pub fn list(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    extract::list_entries(path, token)
}

pub fn create(
    archive_path: &str,
    sources: Vec<String>,
    format: ArchiveFormat,
    compression: ArchiveCompression,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<()> {
    let result = create::create_archive_internal(
        archive_path,
        sources,
        format,
        compression,
        token,
        progress,
    );
    progress.finish();
    result
}

pub fn extract(
    archive_path: &str,
    dest_dir: &str,
    entries: Option<Vec<String>>,
    policy: ConflictPolicy,
    password: Option<String>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let filter = entries.map(|list| list.into_iter().collect());
    extract::extract_internal(
        archive_path,
        dest_dir,
        filter,
        policy,
        password,
        token,
        progress,
    )
}

#[cfg(test)]
mod tests;
