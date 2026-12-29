//! GZIP stream helpers for TAR.GZ archives.

use std::fs::File;
use std::io::{BufReader, BufWriter};

use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;

use crate::archive::format::ArchiveCompression;
use crate::errors::{Result, RustCoreError};

pub fn open_decoder(path: &str) -> Result<GzDecoder<BufReader<File>>> {
    let file = File::open(path).map_err(|e| RustCoreError::from_io(path, e))?;
    Ok(GzDecoder::new(BufReader::new(file)))
}

pub fn create_encoder(
    path: &str,
    compression: ArchiveCompression,
) -> Result<GzEncoder<BufWriter<File>>> {
    let file = File::create(path).map_err(|e| RustCoreError::from_io(path, e))?;
    Ok(GzEncoder::new(
        BufWriter::new(file),
        Compression::new(compression.gzip_level()),
    ))
}
