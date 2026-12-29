//! Typed error surface for the whole core.
//! Every fallible operation returns `Result<_, RustCoreError>`;
//! UniFFI maps this to a sealed Kotlin exception type.

use thiserror::Error;

#[derive(Debug, Error, uniffi::Error)]
pub enum RustCoreError {
    #[error("not found: {0}")]
    NotFound(String),

    #[error("permission denied: {0}")]
    PermissionDenied(String),

    #[error("the operation was cancelled")]
    Cancelled,

    #[error("invalid name: {0}")]
    InvalidName(String),

    #[error("name already exists: {0}")]
    AlreadyExists(String),

    #[error("path is not a directory: {0}")]
    NotADirectory(String),

    #[error("not a file: {0}")]
    NotAFile(String),

    #[error("invalid checksum: {0}")]
    InvalidChecksum(String),

    #[error("file changed while hashing: {0}")]
    FileChanged(String),

    #[error("storage limit reached")]
    LimitReached,

    #[error("archive error: {0}")]
    Archive(String),

    #[error("password protected archive: {0}")]
    PasswordProtected(String),

    #[error("unsafe archive entry: {0}")]
    UnsafeArchive(String),

    #[error("{0}")]
    Io(String),
}

impl RustCoreError {
    /// Map a std::io::Error onto our surface, keeping the meaningful
    /// variants (missing file, denied access, already exists) typed.
    pub fn from_io(path: &str, err: std::io::Error) -> Self {
        match err.kind() {
            std::io::ErrorKind::NotFound => {
                RustCoreError::NotFound(path.to_string())
            }
            std::io::ErrorKind::PermissionDenied => {
                RustCoreError::PermissionDenied(path.to_string())
            }
            std::io::ErrorKind::AlreadyExists => {
                RustCoreError::AlreadyExists(path.to_string())
            }
            _ => RustCoreError::Io(format!("{path}: {err}")),
        }
    }

    pub fn cancelled() -> Self {
        RustCoreError::Cancelled
    }
}

impl From<std::io::Error> for RustCoreError {
    fn from(err: std::io::Error) -> Self {
        // Without a path context we can only generalise.
        RustCoreError::Io(err.to_string())
    }
}

pub type Result<T> = std::result::Result<T, RustCoreError>;