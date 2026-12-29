//! rust_core — the filesystem brain of the offline file manager.
//!
//! Everything filesystem-related lives here: scanning, sorting,
//! file classification, search and mutating operations. Kotlin only
//! handles Android concerns (permissions, UI, intents) and calls in
//! through these exported functions and objects.
//!
//! Concurrency note: no Tokio, no Rayon. Kotlin drives calls from
//! coroutines on the IO dispatcher; long operations check a
//! `CancellationToken` cooperatively.

uniffi::setup_scaffolding!("rust_core");

pub mod archive;
pub mod cancellation;
pub mod checksum;
pub mod entry;
pub mod errors;
pub mod file_types;
pub mod operations;
pub mod scanner;
pub mod search;
pub mod sorting;

use std::sync::Arc;

use cancellation::CancellationToken;
use entry::FileEntry;
use errors::Result;
use scanner::DirectoryCache;
use sorting::SortKey;

/// Scan a single directory (lazy, non-recursive, cancellable).
#[uniffi::export]
pub fn scan_directory(path: &str, token: Arc<CancellationToken>) -> Result<Vec<FileEntry>> {
    scanner::scan_dir(path, &token)
}

/// Sort a listing by the given key. Pure metadata operation,
/// no filesystem access. Takes and returns the vec by value to keep
/// the FFI boundary simple (one copy, no borrowed containers).
#[uniffi::export]
pub fn sort_entries(listing: Vec<FileEntry>, key: SortKey, dirs_first: bool) -> Vec<FileEntry> {
    let mut listing = listing;
    sorting::sort_entries(&mut listing, key, dirs_first);
    listing
}

/// Validate a filename before it reaches the Rust core.
#[uniffi::export]
pub fn validate_filename(name: &str) -> Result<()> {
    operations::validate_name(name)
}

/// Create a folder in `parent`.
#[uniffi::export]
pub fn create_folder(parent: &str, name: &str) -> Result<FileEntry> {
    operations::create_folder(parent, name)
}

/// Create an empty file in `parent`.
#[uniffi::export]
pub fn create_file(parent: &str, name: &str) -> Result<FileEntry> {
    operations::create_file(parent, name)
}

/// Rename an entry inside `parent`.
#[uniffi::export]
pub fn rename_entry(parent: &str, old_name: &str, new_name: &str) -> Result<FileEntry> {
    operations::rename_entry(parent, old_name, new_name)
}

/// Permanently delete a file or folder tree.
#[uniffi::export]
pub fn delete_path(path: &str, is_dir: bool, token: Arc<CancellationToken>) -> Result<()> {
    operations::delete_path(path, is_dir, &token)
}

/// Copy a file or folder tree into `dest_parent`.
#[uniffi::export]
pub fn copy_path(source: &str, dest_parent: &str, token: Arc<CancellationToken>) -> Result<FileEntry> {
    operations::copy_path(source, dest_parent, &token)
}

/// Move a file or folder tree into `dest_parent`.
#[uniffi::export]
pub fn move_path(source: &str, dest_parent: &str, token: Arc<CancellationToken>) -> Result<FileEntry> {
    operations::move_path(source, dest_parent, &token)
}

/// Shared, bounded directory cache. Kotlin holds one instance for the
/// lifetime of the process; it is safe to share across coroutines.
#[derive(uniffi::Object)]
pub struct CoreCache {
    cache: DirectoryCache,
}

#[uniffi::export]
impl CoreCache {
    #[uniffi::constructor]
    pub fn new(capacity: u32) -> Self {
        Self { cache: DirectoryCache::new(capacity as usize) }
    }

    pub fn get(&self, path: &str) -> Option<Vec<FileEntry>> {
        self.cache.get(path)
    }

    pub fn put(&self, path: &str, entries: Vec<FileEntry>) {
        self.cache.put(path, entries)
    }

    pub fn invalidate(&self, path: &str) {
        self.cache.invalidate(path)
    }

    pub fn clear(&self) {
        self.cache.clear()
    }
}

/// Create a search index with a bounded in-memory entry cap.
#[uniffi::export]
pub fn new_search_index(max_entries: u32) -> search::SearchIndex {
    search::SearchIndex::new(max_entries)
}

/// Detect an archive format from its signature (with extension fallback).
#[uniffi::export]
pub fn detect_archive_format(path: &str) -> Result<archive::ArchiveFormat> {
    archive::detect(path)
}

/// List archive entries without extracting file contents.
#[uniffi::export]
pub fn list_archive_entries(
    path: &str,
    token: Arc<CancellationToken>,
) -> Result<Vec<archive::ArchiveEntry>> {
    archive::list(path, &token)
}

/// Create a ZIP/TAR/TAR.GZ archive from one or more files/folders.
#[uniffi::export]
pub fn create_archive(
    archive_path: &str,
    sources: Vec<String>,
    format: archive::ArchiveFormat,
    compression: archive::ArchiveCompression,
    token: Arc<CancellationToken>,
    progress: Arc<archive::OperationProgress>,
) -> Result<()> {
    archive::create(
        archive_path,
        sources,
        format,
        compression,
        &token,
        &progress,
    )
}

/// Extract a whole archive into `dest_dir`.
#[uniffi::export]
pub fn extract_archive(
    archive_path: &str,
    dest_dir: &str,
    policy: archive::ConflictPolicy,
    password: Option<String>,
    token: Arc<CancellationToken>,
    progress: Arc<archive::OperationProgress>,
) -> Result<archive::ExtractionReport> {
    archive::extract(
        archive_path,
        dest_dir,
        None,
        policy,
        password,
        &token,
        &progress,
    )
}

/// Extract selected archive entries (names relative to archive root).
#[uniffi::export]
pub fn extract_archive_entries(
    archive_path: &str,
    dest_dir: &str,
    entries: Vec<String>,
    policy: archive::ConflictPolicy,
    password: Option<String>,
    token: Arc<CancellationToken>,
    progress: Arc<archive::OperationProgress>,
) -> Result<archive::ExtractionReport> {
    archive::extract(
        archive_path,
        dest_dir,
        Some(entries),
        policy,
        password,
        &token,
        &progress,
    )
}

/// Find entry names that would collide with existing paths in `dest_dir`.
#[uniffi::export]
pub fn find_archive_conflicts(archive_path: &str, dest_dir: &str) -> Result<Vec<String>> {
    archive::extract::find_conflicts(archive_path, dest_dir)
}

/// Compute the SHA-256 or BLAKE3 checksum of a single regular file.
#[uniffi::export]
pub fn compute_checksum(
    path: String,
    algorithm: checksum::ChecksumAlgorithm,
    token: Arc<CancellationToken>,
    progress: Arc<archive::OperationProgress>,
) -> Result<checksum::ChecksumResult> {
    checksum::compute(&path, algorithm, &token, &progress)
}

/// Verify a single regular file against an expected SHA-256 or BLAKE3 hash.
#[uniffi::export]
pub fn verify_checksum(
    path: String,
    algorithm: checksum::ChecksumAlgorithm,
    expected: String,
    token: Arc<CancellationToken>,
    progress: Arc<archive::OperationProgress>,
) -> Result<checksum::ChecksumVerification> {
    checksum::verify(&path, algorithm, &expected, &token, &progress)
}
