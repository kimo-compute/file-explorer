//! Cooperative cancellation token shared between Kotlin coroutines and Rust.
//! UniFFI exports it as a reference-semantics object, so Kotlin can call
//! `cancel()` on it from any thread while Rust checks it inside loops.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use crate::errors::{Result, RustCoreError};

#[derive(Debug, Default, uniffi::Object)]
pub struct CancellationToken {
    inner: Arc<AtomicBool>,
}

#[uniffi::export]
impl CancellationToken {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self::default()
    }

    pub fn cancel(&self) {
        self.inner.store(true, Ordering::Relaxed);
    }

    pub fn is_cancelled(&self) -> bool {
        self.inner.load(Ordering::Relaxed)
    }
}

impl CancellationToken {
    pub fn check(&self) -> Result<()> {
        if self.is_cancelled() {
            Err(RustCoreError::cancelled())
        } else {
            Ok(())
        }
    }
}