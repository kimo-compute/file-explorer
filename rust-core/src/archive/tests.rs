use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use super::*;
use crate::archive::safety::sanitize_relative_path;
use crate::cancellation::CancellationToken;

fn temp_dir(name: &str) -> PathBuf {
    let mut p = std::env::temp_dir();
    p.push(format!(
        "fm_archive_test_{}_{}_{}",
        name,
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos()
    ));
    fs::create_dir_all(&p).unwrap();
    p
}

fn make_source(root: &Path) {
    fs::write(root.join("report.pdf"), b"pdf-data").unwrap();
    fs::write(root.join("notes.txt"), b"hello notes").unwrap();
    // Already-compressed extension exercises ZIP Stored method.
    fs::write(root.join("photo.jpg"), b"fake-jpeg-bytes").unwrap();
    let docs = root.join("Documents");
    fs::create_dir_all(docs.join("Empty")).unwrap();
    fs::write(docs.join("invoice.pdf"), b"invoice").unwrap();
    fs::write(docs.join("日本語🎉.txt"), b"unicode").unwrap();
}

fn create_and_extract(format: ArchiveFormat, ext: &str, store: bool) {
    let work = temp_dir(&format!("roundtrip_{ext}"));
    let src = work.join("src");
    fs::create_dir_all(&src).unwrap();
    make_source(&src);
    let archive = work.join(format!("Archive.{ext}"));
    let sources = vec![
        src.join("report.pdf").to_string_lossy().into_owned(),
        src.join("notes.txt").to_string_lossy().into_owned(),
        src.join("photo.jpg").to_string_lossy().into_owned(),
        src.join("Documents").to_string_lossy().into_owned(),
    ];
    let token = CancellationToken::new();
    let progress = OperationProgress::new();
    create(&archive.to_string_lossy(), sources, format, ArchiveCompression::Fast, &token, &progress).unwrap();
    assert!(progress.snapshot().finished);

    let entries = list(&archive.to_string_lossy(), &token).unwrap();
    let names: Vec<String> = entries.iter().map(|e| e.name.clone()).collect();
    assert!(names.contains(&"report.pdf".to_string()), "names={names:?}");
    assert!(names.contains(&"Documents/invoice.pdf".to_string()));
    assert!(names.contains(&"Documents/日本語🎉.txt".to_string()));
    assert!(names.contains(&"Documents/Empty".to_string()));
    assert!(!names.iter().any(|n| n.starts_with('/')));
    assert!(!names.iter().any(|n| n.contains("src/")));

    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    let progress2 = OperationProgress::new();
    let report = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Fail,
        None,
        &token,
        &progress2,
    )
    .unwrap();
    assert_eq!(report.extracted, 5);
    assert!(progress2.snapshot().finished);
    assert_eq!(fs::read(out.join("report.pdf")).unwrap(), b"pdf-data");
    assert_eq!(fs::read(out.join("notes.txt")).unwrap(), b"hello notes");
    assert_eq!(fs::read(out.join("photo.jpg")).unwrap(), b"fake-jpeg-bytes");
    assert_eq!(fs::read(out.join("Documents/invoice.pdf")).unwrap(), b"invoice");
    assert_eq!(
        fs::read(out.join("Documents/日本語🎉.txt")).unwrap(),
        b"unicode"
    );
    assert!(out.join("Documents/Empty").is_dir());
    assert!(!out.join("Documents/Empty").join("../evil").exists());
    let _ = store;
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn zip_roundtrip_nested_unicode_and_empty_dirs() {
    create_and_extract(ArchiveFormat::Zip, "zip", false);
}

#[test]
fn tar_roundtrip_nested_unicode_and_empty_dirs() {
    create_and_extract(ArchiveFormat::Tar, "tar", false);
}

#[test]
fn tar_gz_roundtrip_nested_unicode_and_empty_dirs() {
    create_and_extract(ArchiveFormat::TarGz, "tar.gz", false);
}

#[test]
fn rejects_rar_creation() {
    let work = temp_dir("rar_create");
    let src = work.join("a.txt");
    fs::write(&src, b"x").unwrap();
    let token = CancellationToken::new();
    let progress = OperationProgress::new();
    let err = create(
        &work.join("out.rar").to_string_lossy(),
        vec![src.to_string_lossy().into_owned()],
        ArchiveFormat::Rar,
        ArchiveCompression::Fast,
        &token,
        &progress,
    )
    .unwrap_err();
    assert!(matches!(err, crate::errors::RustCoreError::Archive(_)));
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn detects_formats_by_signature() {
    let work = temp_dir("detect");
    let src = work.join("src");
    fs::create_dir_all(&src).unwrap();
    make_source(&src);
    let token = CancellationToken::new();
    for (format, ext, expected) in [
        (ArchiveFormat::Zip, "zip", ArchiveFormat::Zip),
        (ArchiveFormat::Tar, "tar", ArchiveFormat::Tar),
        (ArchiveFormat::TarGz, "bin", ArchiveFormat::TarGz),
    ] {
        let path = work.join(format!("arch.{ext}"));
        let progress = OperationProgress::new();
        create(
            &path.to_string_lossy(),
            vec![src.join("notes.txt").to_string_lossy().into_owned()],
            format,
            ArchiveCompression::Fast,
            &token,
            &progress,
        )
        .unwrap();
        assert_eq!(detect(&path.to_string_lossy()).unwrap(), expected);
        if ext == "bin" {
            // TAR.GZ is signature-detected even without a .gz extension.
            assert_eq!(
                detect(&path.to_string_lossy()).unwrap(),
                ArchiveFormat::TarGz
            );
        }
    }
    let rar = work.join("fake.rar");
    fs::write(&rar, b"Rar!\x1a\x07\x01\x00").unwrap();
    assert_eq!(detect(&rar.to_string_lossy()).unwrap(), ArchiveFormat::Rar);
    let corrupt = work.join("corrupt.zip");
    fs::write(&corrupt, b"not a zip at all").unwrap();
    assert!(list(&corrupt.to_string_lossy(), &token).is_err());
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn rejects_path_traversal_and_absolute_paths() {
    assert!(sanitize_relative_path("../evil").is_err());
    assert!(sanitize_relative_path("a/../../evil").is_err());
    assert!(sanitize_relative_path("/etc/passwd").is_err());
    assert!(sanitize_relative_path("C:\\Windows\\evil").is_err());
    assert!(sanitize_relative_path("a/b/../c").is_err());
    assert_eq!(sanitize_relative_path("a/./b").unwrap(), "a/b");
    assert!(sanitize_relative_path("").is_err());
}

#[test]
fn tar_extraction_rejects_traversal_without_writing_outside() {
    let work = temp_dir("tar_traversal");
    // Build a minimal raw tar with a "../evil.txt" entry.
    let mut block = [0u8; 512];
    let name = b"../evil.txt";
    block[..name.len()].copy_from_slice(name);
    block[100..108].copy_from_slice(b"0000644\0");
    block[108..116].copy_from_slice(b"0000000\0");
    block[116..124].copy_from_slice(b"0000000\0");
    block[124..136].copy_from_slice(b"00000000003\0");
    block[136..148].copy_from_slice(b"00000000000\0");
    block[148..156].copy_from_slice(b"        ");
    block[156] = b'0';
    let sum: u32 = block.iter().map(|b| *b as u32).sum();
    let cks = format!("{:06o}\0 ", sum);
    block[148..156].copy_from_slice(cks.as_bytes());
    let mut archive_bytes = Vec::new();
    archive_bytes.extend_from_slice(&block);
    let mut content = [0u8; 512];
    content[..3].copy_from_slice(b"abc");
    archive_bytes.extend_from_slice(&content);
    archive_bytes.extend_from_slice(&[0u8; 1024]);

    let archive_path = work.join("evil.tar");
    fs::write(&archive_path, archive_bytes).unwrap();
    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    let token = CancellationToken::new();
    let progress = OperationProgress::new();
    let err = extract(
        &archive_path.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Fail,
        None,
        &token,
        &progress,
    )
    .unwrap_err();
    assert!(
        matches!(err, crate::errors::RustCoreError::UnsafeArchive(_) | crate::errors::RustCoreError::Archive(_)),
        "unexpected err: {err:?}"
    );
    assert!(!work.join("evil.txt").exists());
    assert!(!out.join("evil.txt").exists());
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn conflict_policies_do_not_silently_overwrite() {
    let work = temp_dir("conflicts");
    let src = work.join("src");
    fs::create_dir_all(&src).unwrap();
    fs::write(src.join("a.txt"), b"new").unwrap();
    let archive = work.join("a.zip");
    let token = CancellationToken::new();
    let progress = OperationProgress::new();
    create(
        &archive.to_string_lossy(),
        vec![src.join("a.txt").to_string_lossy().into_owned()],
        ArchiveFormat::Zip,
        ArchiveCompression::Fast,
        &token,
        &progress,
    )
    .unwrap();

    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    fs::write(out.join("a.txt"), b"old").unwrap();
    assert_eq!(
        find_conflicts_safe(&archive, &out).len(),
        1
    );

    // Fail (default) refuses to overwrite.
    let err = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Fail,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap_err();
    assert!(matches!(err, crate::errors::RustCoreError::AlreadyExists(_)));
    assert_eq!(fs::read(out.join("a.txt")).unwrap(), b"old");

    // Skip keeps existing.
    let r = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Skip,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    assert_eq!(r.extracted, 0);
    assert_eq!(r.skipped, 1);
    assert_eq!(fs::read(out.join("a.txt")).unwrap(), b"old");

    // Rename keeps both.
    let r = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Rename,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    assert_eq!(r.extracted, 1);
    assert_eq!(r.renamed, 1);
    assert_eq!(fs::read(out.join("a.txt")).unwrap(), b"old");
    assert_eq!(fs::read(out.join("a (1).txt")).unwrap(), b"new");

    // Overwrite replaces only when explicitly chosen.
    let r = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Overwrite,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    assert_eq!(r.extracted, 1);
    assert_eq!(fs::read(out.join("a.txt")).unwrap(), b"new");
    fs::remove_dir_all(&work).unwrap();
}

fn find_conflicts_safe(archive: &Path, out: &Path) -> Vec<String> {
    super::extract::find_conflicts(&archive.to_string_lossy(), &out.to_string_lossy()).unwrap()
}

#[test]
fn extract_selected_entries_only() {
    let work = temp_dir("selected");
    let src = work.join("src");
    fs::create_dir_all(&src).unwrap();
    make_source(&src);
    let archive = work.join("a.tar");
    let token = CancellationToken::new();
    create(
        &archive.to_string_lossy(),
        vec![
            src.join("report.pdf").to_string_lossy().into_owned(),
            src.join("Documents").to_string_lossy().into_owned(),
        ],
        ArchiveFormat::Tar,
        ArchiveCompression::Fast,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    let report = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        Some(vec!["Documents/invoice.pdf".to_string()]),
        ConflictPolicy::Fail,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    assert_eq!(report.extracted, 1);
    assert!(out.join("Documents/invoice.pdf").exists());
    assert!(!out.join("report.pdf").exists());
    assert!(!out.join("Documents/日本語🎉.txt").exists());
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn cancelled_operations_return_cancelled_and_cleanup() {
    let work = temp_dir("cancel");
    let src = work.join("src");
    fs::create_dir_all(&src).unwrap();
    make_source(&src);
    let archive = work.join("a.zip");
    let token = CancellationToken::new();
    let progress = OperationProgress::new();
    create(
        &archive.to_string_lossy(),
        vec![src.join("Documents").to_string_lossy().into_owned()],
        ArchiveFormat::Zip,
        ArchiveCompression::Fast,
        &token,
        &progress,
    )
    .unwrap();
    assert!(!work.join(".a.zip.fm").exists());

    // Cancel creation mid-stream on a larger source.
    let big_src = work.join("big.bin");
    fs::write(&big_src, vec![7u8; 512 * 1024]).unwrap();
    let cancel = CancellationToken::new();
    cancel.cancel();
    let out_archive = work.join("cancelled.zip");
    let err = create(
        &out_archive.to_string_lossy(),
        vec![big_src.to_string_lossy().into_owned()],
        ArchiveFormat::Zip,
        ArchiveCompression::Fast,
        &cancel,
        &OperationProgress::new(),
    )
    .unwrap_err();
    assert!(matches!(err, crate::errors::RustCoreError::Cancelled));
    assert!(!out_archive.exists());

    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    let cancel2 = CancellationToken::new();
    cancel2.cancel();
    let err = extract(
        &archive.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Fail,
        None,
        &cancel2,
        &OperationProgress::new(),
    )
    .unwrap_err();
    assert!(matches!(err, crate::errors::RustCoreError::Cancelled));
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn progress_object_export_is_shareable() {
    let token = Arc::new(CancellationToken::new());
    let progress = Arc::new(OperationProgress::new());
    let snap = progress.snapshot();
    assert_eq!(snap.processed, 0);
    assert!(!snap.finished);
    token.cancel();
    assert!(token.is_cancelled());
}

fn rar4_header(mut buf: Vec<u8>) -> Vec<u8> {
    let crc16 = (crc32fast::hash(&buf[2..]) & 0xFFFF) as u16;
    buf[0..2].copy_from_slice(&crc16.to_le_bytes());
    buf
}

fn build_rar4_stored_archive(name: &str, content: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    out.extend_from_slice(b"Rar!\x1a\x07\x00");
    // Archive header
    let mut header = Vec::new();
    header.extend_from_slice(&[0u8, 0u8]);
    header.push(0x73);
    header.extend_from_slice(&0u16.to_le_bytes());
    header.extend_from_slice(&13u16.to_le_bytes());
    header.extend_from_slice(&[0u8; 6]);
    out.extend_from_slice(&rar4_header(header));
    // File header
    let name_bytes = name.as_bytes();
    let header_size: u16 = (7 + 25 + name_bytes.len()) as u16;
    let crc = crc32fast::hash(content);
    let mut file_header = Vec::new();
    file_header.extend_from_slice(&[0u8, 0u8]);
    file_header.push(0x74);
    file_header.extend_from_slice(&0x8000u16.to_le_bytes());
    file_header.extend_from_slice(&header_size.to_le_bytes());
    file_header.extend_from_slice(&(content.len() as u32).to_le_bytes());
    file_header.extend_from_slice(&(content.len() as u32).to_le_bytes());
    file_header.push(3); // Unix
    file_header.extend_from_slice(&crc.to_le_bytes());
    file_header.extend_from_slice(&0u32.to_le_bytes());
    file_header.push(29);
    file_header.push(0x30); // store
    file_header.extend_from_slice(&(name_bytes.len() as u16).to_le_bytes());
    file_header.extend_from_slice(&0u32.to_le_bytes());
    file_header.extend_from_slice(name_bytes);
    out.extend_from_slice(&rar4_header(file_header));
    out.extend_from_slice(content);
    // End header
    let mut end = Vec::new();
    end.extend_from_slice(&[0u8, 0u8]);
    end.push(0x7B);
    end.extend_from_slice(&0u16.to_le_bytes());
    end.extend_from_slice(&7u16.to_le_bytes());
    out.extend_from_slice(&rar4_header(end));
    out
}

#[test]
fn rar4_stored_archive_lists_and_extracts() {
    let work = temp_dir("rar4");
    let archive_path = work.join("sample.rar");
    let content = b"RAR4 stored content";
    fs::write(&archive_path, build_rar4_stored_archive("inside/hello.txt", content)).unwrap();
    assert_eq!(detect(&archive_path.to_string_lossy()).unwrap(), ArchiveFormat::Rar);
    let token = CancellationToken::new();
    let entries = list(&archive_path.to_string_lossy(), &token).unwrap();
    assert_eq!(entries.len(), 1);
    assert_eq!(entries[0].name, "inside/hello.txt");
    assert_eq!(entries[0].size, content.len() as u64);
    let out = work.join("out");
    fs::create_dir_all(&out).unwrap();
    let report = extract(
        &archive_path.to_string_lossy(),
        &out.to_string_lossy(),
        None,
        ConflictPolicy::Fail,
        None,
        &token,
        &OperationProgress::new(),
    )
    .unwrap();
    assert_eq!(report.extracted, 1);
    assert_eq!(fs::read(out.join("inside/hello.txt")).unwrap(), content);
    fs::remove_dir_all(&work).unwrap();
}

#[test]
fn zip_stored_for_compressed_extensions() {
    assert!(zip_backend::store_candidate("photo.JPG"));
    assert!(zip_backend::store_candidate("video.mp4"));
    assert!(zip_backend::store_candidate("existing.zip"));
    assert!(!zip_backend::store_candidate("notes.txt"));
}
