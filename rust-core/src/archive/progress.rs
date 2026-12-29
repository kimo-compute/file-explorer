//! Cooperative progress reporting for long-running archive operations.
//! Kotlin keeps the exported object and polls `snapshot()` while the
//! synchronous Rust call runs on an IO worker.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ProgressSnapshot {
    pub processed: u64,
    pub total: u64,
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub current: String,
    pub finished: bool,
}

#[derive(uniffi::Object)]
pub struct OperationProgress {
    processed: AtomicU64,
    total: AtomicU64,
    bytes_done: AtomicU64,
    bytes_total: AtomicU64,
    current: Mutex<String>,
    finished: AtomicBool,
}

#[uniffi::export]
impl OperationProgress {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self::default()
    }

    pub fn snapshot(&self) -> ProgressSnapshot {
        ProgressSnapshot {
            processed: self.processed.load(Ordering::Relaxed),
            total: self.total.load(Ordering::Relaxed),
            bytes_done: self.bytes_done.load(Ordering::Relaxed),
            bytes_total: self.bytes_total.load(Ordering::Relaxed),
            current: self.current.lock().unwrap().clone(),
            finished: self.finished.load(Ordering::Relaxed),
        }
    }
}

impl Default for OperationProgress {
    fn default() -> Self {
        Self {
            processed: AtomicU64::new(0),
            total: AtomicU64::new(0),
            bytes_done: AtomicU64::new(0),
            bytes_total: AtomicU64::new(0),
            current: Mutex::new(String::new()),
            finished: AtomicBool::new(false),
        }
    }
}

impl OperationProgress {
    pub fn set_total(&self, total: u64) {
        self.total.store(total, Ordering::Relaxed);
    }

    pub fn set_bytes_total(&self, total: u64) {
        self.bytes_total.store(total, Ordering::Relaxed);
    }

    pub fn set_current(&self, name: impl Into<String>) {
        if let Ok(mut guard) = self.current.lock() {
            *guard = name.into();
        }
    }

    pub fn advance_file(&self) {
        self.processed.fetch_add(1, Ordering::Relaxed);
    }

    pub fn add_bytes(&self, bytes: u64) {
        if bytes > 0 {
            self.bytes_done.fetch_add(bytes, Ordering::Relaxed);
        }
    }

    pub fn finish(&self) {
        self.finished.store(true, Ordering::Relaxed);
    }
}
