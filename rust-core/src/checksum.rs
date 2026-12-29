//! Streaming SHA-256 and BLAKE3 checksum generation and verification.
//! Files are read sequentially in fixed-size chunks; the whole file is never
//! loaded into memory.

use std::fs::{self, File};
use std::io::Read;
use std::path::Path;

use sha2::{Digest, Sha256};

use crate::archive::OperationProgress;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

const CHUNK_SIZE: usize = 64 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChecksumAlgorithm {
    Sha256,
    Blake3,
}

impl ChecksumAlgorithm {
    pub fn hex_length(self) -> usize {
        match self {
            ChecksumAlgorithm::Sha256 | ChecksumAlgorithm::Blake3 => 64,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChecksumResult {
    pub algorithm: ChecksumAlgorithm,
    pub checksum: String,
    pub bytes_read: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChecksumVerification {
    pub algorithm: ChecksumAlgorithm,
    pub actual: String,
    pub expected: String,
    pub matches: bool,
    pub bytes_read: u64,
}

enum StreamingHasher {
    Sha256(Sha256),
    Blake3(blake3::Hasher),
}

impl StreamingHasher {
    fn new(algorithm: ChecksumAlgorithm) -> Self {
        match algorithm {
            ChecksumAlgorithm::Sha256 => Self::Sha256(Sha256::new()),
            ChecksumAlgorithm::Blake3 => Self::Blake3(blake3::Hasher::new()),
        }
    }

    fn update(&mut self, data: &[u8]) {
        match self {
            Self::Sha256(hasher) => hasher.update(data),
            Self::Blake3(hasher) => {
                hasher.update(data);
            }
        }
    }

    fn finalize_hex(self) -> String {
        match self {
            Self::Sha256(hasher) => {
                let digest = hasher.finalize();
                to_hex(digest.as_ref())
            }
            Self::Blake3(hasher) => to_hex(hasher.finalize().as_bytes()),
        }
    }
}

fn to_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &byte in bytes {
        out.push(HEX[(byte >> 4) as usize] as char);
        out.push(HEX[(byte & 0x0f) as usize] as char);
    }
    out
}

fn validate_expected(expected: &str, algorithm: ChecksumAlgorithm) -> Result<String> {
    let trimmed = expected.trim();
    let expected_len = algorithm.hex_length();
    if trimmed.len() != expected_len || !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(RustCoreError::InvalidChecksum(format!(
            "expected {expected_len} hexadecimal characters"
        )));
    }
    Ok(trimmed.to_ascii_lowercase())
}

/// Common streaming implementation shared by generation and verification.
fn hash_file(
    path: &str,
    algorithm: ChecksumAlgorithm,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<(String, u64)> {
    let file_path = Path::new(path);
    let path_meta_before = fs::metadata(file_path)
        .map_err(|err| RustCoreError::from_io(path, err))?;
    if !path_meta_before.is_file() {
        return Err(RustCoreError::NotAFile(path.to_string()));
    }

    let mut file = File::open(file_path)
        .map_err(|err| RustCoreError::from_io(path, err))?;
    let opened_meta = file.metadata()
        .map_err(|err| RustCoreError::from_io(path, err))?;
    if !opened_meta.is_file() {
        return Err(RustCoreError::NotAFile(path.to_string()));
    }

    let start_len = opened_meta.len();
    let start_modified = opened_meta.modified().ok();
    if path_meta_before.len() != start_len
        || path_meta_before.modified().ok() != start_modified
    {
        return Err(RustCoreError::FileChanged(path.to_string()));
    }

    progress.set_total(1);
    progress.set_bytes_total(start_len);
    progress.set_current(path.to_string());

    let mut hasher = StreamingHasher::new(algorithm);
    let mut buffer = [0u8; CHUNK_SIZE];
    let mut bytes_read = 0u64;

    loop {
        token.check()?;
        let read = file
            .read(&mut buffer)
            .map_err(|err| RustCoreError::from_io(path, err))?;
        if read == 0 {
            break;
        }
        hasher.update(&buffer[..read]);
        bytes_read += read as u64;
        progress.add_bytes(read as u64);
    }

    token.check()?;

    // Re-check both the open handle and the path so in-place edits, appends,
    // truncation, replacement, or deletion during hashing are not accepted.
    let handle_meta_after = file
        .metadata()
        .map_err(|err| RustCoreError::from_io(path, err))?;
    let path_meta_after = fs::metadata(file_path).map_err(|err| match err.kind() {
        std::io::ErrorKind::NotFound => RustCoreError::FileChanged(path.to_string()),
        _ => RustCoreError::from_io(path, err),
    })?;

    let unchanged = bytes_read == start_len
        && handle_meta_after.is_file()
        && path_meta_after.is_file()
        && handle_meta_after.len() == start_len
        && path_meta_after.len() == start_len
        && handle_meta_after.modified().ok() == start_modified
        && path_meta_after.modified().ok() == start_modified;

    if !unchanged {
        return Err(RustCoreError::FileChanged(path.to_string()));
    }

    progress.advance_file();
    progress.finish();
    Ok((hasher.finalize_hex(), bytes_read))
}

pub fn compute(
    path: &str,
    algorithm: ChecksumAlgorithm,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ChecksumResult> {
    let (checksum, bytes_read) = hash_file(path, algorithm, token, progress)?;
    Ok(ChecksumResult {
        algorithm,
        checksum,
        bytes_read,
    })
}

pub fn verify(
    path: &str,
    algorithm: ChecksumAlgorithm,
    expected: &str,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ChecksumVerification> {
    // Validate the supplied hex string before reading the file at all.
    let expected_normalized = validate_expected(expected, algorithm)?;
    let (actual, bytes_read) = hash_file(path, algorithm, token, progress)?;
    let matches = actual.eq_ignore_ascii_case(&expected_normalized);
    Ok(ChecksumVerification {
        algorithm,
        actual,
        expected: expected_normalized,
        matches,
        bytes_read,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::errors::RustCoreError;
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::time::{SystemTime, UNIX_EPOCH};

    static COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TempFile {
        path: std::path::PathBuf,
    }

    impl TempFile {
        fn new(name: &str, contents: &[u8]) -> Self {
            let unique = COUNTER.fetch_add(1, Ordering::Relaxed);
            let nanos = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos();
            let path = std::env::temp_dir().join(format!(
                "fm_checksum_{}_{}_{}_{}",
                std::process::id(),
                unique,
                nanos,
                name
            ));
            fs::write(&path, contents).unwrap();
            Self { path }
        }

        fn path_str(&self) -> String {
            self.path.to_string_lossy().into_owned()
        }
    }

    impl Drop for TempFile {
        fn drop(&mut self) {
            let _ = fs::remove_file(&self.path);
        }
    }

    fn compute_path(path: &str, algorithm: ChecksumAlgorithm) -> Result<ChecksumResult> {
        compute(
            path,
            algorithm,
            &CancellationToken::new(),
            &OperationProgress::new(),
        )
    }

    #[test]
    fn sha256_known_vectors() {
        let empty = TempFile::new("empty_sha", b"");
        let empty_result = compute_path(&empty.path_str(), ChecksumAlgorithm::Sha256).unwrap();
        assert_eq!(
            empty_result.checksum,
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
        assert_eq!(empty_result.bytes_read, 0);

        let abc = TempFile::new("abc_sha", b"abc");
        let abc_result = compute_path(&abc.path_str(), ChecksumAlgorithm::Sha256).unwrap();
        assert_eq!(
            abc_result.checksum,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(abc_result.bytes_read, 3);
    }

    #[test]
    fn blake3_known_vectors() {
        let empty = TempFile::new("empty_blake3", b"");
        let empty_result = compute_path(&empty.path_str(), ChecksumAlgorithm::Blake3).unwrap();
        assert_eq!(
            empty_result.checksum,
            "af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262"
        );
        assert_eq!(empty_result.bytes_read, 0);

        let abc = TempFile::new("abc_blake3", b"abc");
        let abc_result = compute_path(&abc.path_str(), ChecksumAlgorithm::Blake3).unwrap();
        assert_eq!(
            abc_result.checksum,
            "6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85"
        );
    }

    #[test]
    fn large_file_streams_in_chunks() {
        let data: Vec<u8> = (0..250_000).map(|i| (i % 251) as u8).collect();
        let file = TempFile::new("large", &data);

        let sha = compute_path(&file.path_str(), ChecksumAlgorithm::Sha256).unwrap();
        let expected_sha = to_hex(Sha256::digest(&data).as_ref());
        assert_eq!(sha.checksum, expected_sha);
        assert_eq!(sha.bytes_read, data.len() as u64);

        let blake = compute_path(&file.path_str(), ChecksumAlgorithm::Blake3).unwrap();
        let expected_blake = blake3::hash(&data).to_hex().to_string();
        assert_eq!(blake.checksum, expected_blake);
        assert_eq!(blake.bytes_read, data.len() as u64);
    }

    #[test]
    fn verification_matches_and_reports_mismatch() {
        let file = TempFile::new("verify", b"checksum verification content");
        let computed = compute_path(&file.path_str(), ChecksumAlgorithm::Sha256).unwrap();

        let matched = verify(
            &file.path_str(),
            ChecksumAlgorithm::Sha256,
            &computed.checksum.to_uppercase(),
            &CancellationToken::new(),
            &OperationProgress::new(),
        )
        .unwrap();
        assert!(matched.matches);
        assert_eq!(matched.actual, computed.checksum);
        assert_eq!(matched.expected, computed.checksum);

        let mismatch = verify(
            &file.path_str(),
            ChecksumAlgorithm::Sha256,
            &"0".repeat(64),
            &CancellationToken::new(),
            &OperationProgress::new(),
        )
        .unwrap();
        assert!(!mismatch.matches);
        assert_eq!(mismatch.actual, computed.checksum);
    }

    #[test]
    fn verification_rejects_invalid_hex_before_hashing() {
        let file = TempFile::new("invalid", b"data");
        let result = verify(
            &file.path_str(),
            ChecksumAlgorithm::Blake3,
            "not-a-valid-checksum",
            &CancellationToken::new(),
            &OperationProgress::new(),
        );
        assert!(matches!(result, Err(RustCoreError::InvalidChecksum(_))));
    }

    #[test]
    fn rejects_directories_and_missing_files() {
        let dir = std::env::temp_dir();
        let dir_result = compute_path(&dir.to_string_lossy(), ChecksumAlgorithm::Sha256);
        assert!(matches!(dir_result, Err(RustCoreError::NotAFile(_))));

        let missing = std::env::temp_dir().join("fm_checksum_definitely_missing_file");
        let missing_result =
            compute_path(&missing.to_string_lossy(), ChecksumAlgorithm::Sha256);
        assert!(matches!(missing_result, Err(RustCoreError::NotFound(_))));
    }

    #[test]
    fn cancellation_is_cooperative() {
        let file = TempFile::new("cancel", &vec![7u8; CHUNK_SIZE * 4]);
        let token = CancellationToken::new();
        token.cancel();
        let result = compute(
            &file.path_str(),
            ChecksumAlgorithm::Sha256,
            &token,
            &OperationProgress::new(),
        );
        assert!(matches!(result, Err(RustCoreError::Cancelled)));
    }
}
