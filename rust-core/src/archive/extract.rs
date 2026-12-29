//! Shared extraction orchestration: conflict resolution, limits, staging,
//! path confinement and progress. Archive-specific decoders feed this context.

use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};

use crate::archive::format::{detect_format, ArchiveFormat, ConflictPolicy};
use crate::archive::progress::OperationProgress;
use crate::archive::rar_backend;
use crate::archive::safety::{
    ensure_available_space, ensure_dir, safe_target, sanitize_relative_path, StagedFile,
    MAX_ARCHIVE_ENTRIES, MAX_SINGLE_EXTRACTED, MAX_TOTAL_EXTRACTED,
};
use crate::archive::tar_backend;
use crate::archive::zip_backend;
use crate::archive::ArchiveEntry;
use crate::cancellation::CancellationToken;
use crate::errors::{Result, RustCoreError};

#[derive(Debug, Clone, Default, uniffi::Record)]
pub struct ExtractionReport {
    pub extracted: u64,
    pub skipped: u64,
    pub renamed: u64,
    pub bytes_written: u64,
}

pub struct ExtractContext<'a> {
    pub dest: PathBuf,
    pub policy: ConflictPolicy,
    pub filter: Option<&'a HashSet<String>>,
    pub token: &'a CancellationToken,
    pub progress: &'a OperationProgress,
    pub report: ExtractionReport,
    used: HashSet<PathBuf>,
    remaps: Vec<(String, String)>,
    skipped_prefixes: Vec<String>,
    committed_bytes: u64,
}

impl<'a> ExtractContext<'a> {
    pub fn new(
        dest: &Path,
        policy: ConflictPolicy,
        filter: Option<&'a HashSet<String>>,
        token: &'a CancellationToken,
        progress: &'a OperationProgress,
    ) -> Self {
        Self {
            dest: dest.to_path_buf(),
            policy,
            filter,
            token,
            progress,
            report: ExtractionReport::default(),
            used: HashSet::new(),
            remaps: Vec::new(),
            skipped_prefixes: Vec::new(),
            committed_bytes: 0,
        }
    }

    pub fn selected(&self, rel: &str) -> bool {
        let Some(filter) = self.filter else {
            return true;
        };
        if filter.contains(rel) {
            return true;
        }
        let mut prefix = String::new();
        for component in rel.split('/') {
            if !prefix.is_empty() {
                if filter.contains(&prefix) {
                    return true;
                }
                prefix.push('/');
            }
            prefix.push_str(component);
        }
        false
    }

    fn apply_remaps(&self, rel: &str) -> String {
        let mut current = rel.to_string();
        for (old, new) in &self.remaps {
            if current == *old {
                current = new.clone();
            } else if let Some(rest) = current.strip_prefix(&format!("{old}/")) {
                current = format!("{new}/{rest}");
            }
        }
        current
    }

    pub fn advance_progress(&mut self, name: &str) {
        self.progress.set_current(name.to_string());
        self.progress.advance_file();
    }

    pub fn record_skipped(&mut self, name: &str) {
        self.report.skipped += 1;
        self.advance_progress(name);
    }

    pub fn prepare_dir(&mut self, raw_rel: &str) -> Result<()> {
        self.token.check()?;
        let clean = sanitize_relative_path(raw_rel)?;
        let rel = self.apply_remaps(&clean);
        if self.skipped_prefixes.iter().any(|p| rel == *p || rel.starts_with(&format!("{p}/"))) {
            return Ok(());
        }
        let target = safe_target(&self.dest, &rel)?;
        if self.used.contains(&target) {
            return Ok(());
        }
        match fs::symlink_metadata(&target) {
            Ok(md) if md.is_dir() && !md.file_type().is_symlink() => {
                self.used.insert(target);
                Ok(())
            }
            Ok(md) => {
                if md.file_type().is_symlink() {
                    return Err(RustCoreError::UnsafeArchive(format!(
                        "refusing to replace symlink: {}",
                        target.display()
                    )));
                }
                match self.policy {
                    ConflictPolicy::Fail => Err(RustCoreError::AlreadyExists(
                        target.display().to_string(),
                    )),
                    ConflictPolicy::Skip => {
                        self.report.skipped += 1;
                        self.skipped_prefixes.push(rel);
                        Ok(())
                    }
                    ConflictPolicy::Overwrite => {
                        if md.is_dir() {
                            self.used.insert(target);
                            return Ok(());
                        }
                        fs::remove_file(&target).map_err(|e| {
                            RustCoreError::from_io(&target.display().to_string(), e)
                        })?;
                        ensure_dir(&target)?;
                        self.used.insert(target);
                        Ok(())
                    }
                    ConflictPolicy::Rename => {
                        let mut attempt = 0u64;
                        loop {
                            attempt += 1;
                            if attempt > 10_000 {
                                return Err(RustCoreError::LimitReached);
                            }
                            let candidate = renamed_candidate(&rel, attempt, true);
                            let new_target = safe_target(&self.dest, &candidate)?;
                            if self.used.contains(&new_target) {
                                continue;
                            }
                            match fs::symlink_metadata(&new_target) {
                                Ok(_) => continue,
                                Err(e) if e.kind() == io::ErrorKind::NotFound => {
                                    ensure_dir(&new_target)?;
                                    self.used.insert(new_target);
                                    self.remaps.push((rel.clone(), candidate));
                                    self.report.renamed += 1;
                                    return Ok(());
                                }
                                Err(e) => {
                                    return Err(RustCoreError::from_io(
                                        &new_target.display().to_string(),
                                        e,
                                    ))
                                }
                            }
                        }
                    }
                }
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {
                ensure_dir(&target)?;
                self.used.insert(target);
                Ok(())
            }
            Err(e) => Err(RustCoreError::from_io(&target.display().to_string(), e)),
        }
    }

    pub fn prepare_file(
        &mut self,
        raw_rel: &str,
        declared_size: u64,
    ) -> Result<Option<(StagedFile, File)>> {
        self.token.check()?;
        if declared_size > MAX_SINGLE_EXTRACTED {
            return Err(RustCoreError::Archive(format!(
                "file exceeds maximum allowed size: {raw_rel}"
            )));
        }
        let clean = sanitize_relative_path(raw_rel)?;
        let rel = self.apply_remaps(&clean);
        if self.skipped_prefixes.iter().any(|p| rel == *p || rel.starts_with(&format!("{p}/"))) {
            self.report.skipped += 1;
            return Ok(None);
        }

        let mut candidate = rel.clone();
        let mut attempt = 0u64;
        loop {
            self.token.check()?;
            let target = safe_target(&self.dest, &candidate)?;
            let used_conflict = self.used.contains(&target);
            let existing = fs::symlink_metadata(&target);
            let exists = existing.is_ok();
            if let Ok(ref md) = existing {
                if md.file_type().is_symlink() {
                    return Err(RustCoreError::UnsafeArchive(format!(
                        "refusing to extract over symlink: {}",
                        target.display()
                    )));
                }
            }
            let conflict = used_conflict || exists;
            if !conflict {
                let (staged, file) = StagedFile::new(target.clone(), false)?;
                self.used.insert(target);
                if candidate != rel {
                    self.report.renamed += 1;
                }
                return Ok(Some((staged, file)));
            }

            match self.policy {
                ConflictPolicy::Fail => {
                    return Err(RustCoreError::AlreadyExists(candidate));
                }
                ConflictPolicy::Skip => {
                    self.report.skipped += 1;
                    return Ok(None);
                }
                ConflictPolicy::Overwrite => {
                    if let Ok(ref md) = existing {
                        if md.is_dir() {
                            return Err(RustCoreError::AlreadyExists(candidate));
                        }
                    }
                    let overwrite = exists;
                    let (staged, file) = StagedFile::new(target.clone(), overwrite)?;
                    self.used.insert(target);
                    if candidate != rel {
                        self.report.renamed += 1;
                    }
                    return Ok(Some((staged, file)));
                }
                ConflictPolicy::Rename => {
                    attempt += 1;
                    if attempt > 10_000 {
                        return Err(RustCoreError::LimitReached);
                    }
                    candidate = renamed_candidate(&rel, attempt, false);
                }
            }
        }
    }

    /// Copy a decoded entry stream into the staged file with bounded buffers,
    /// per-file/total size caps, cancellation and progress accounting.
    pub fn copy_into<R: Read + ?Sized, W: Write + ?Sized>(
        &mut self,
        reader: &mut R,
        writer: &mut W,
        declared: u64,
    ) -> Result<u64> {
        let mut buf = vec![0u8; 64 * 1024];
        let mut total = 0u64;
        let hard_limit = if declared > 0 {
            declared.min(MAX_SINGLE_EXTRACTED)
        } else {
            MAX_SINGLE_EXTRACTED
        };
        loop {
            self.token.check()?;
            let n = reader
                .read(&mut buf)
                .map_err(|e| RustCoreError::Archive(format!("read failed: {e}")))?;
            if n == 0 {
                break;
            }
            total = total.saturating_add(n as u64);
            if total > MAX_SINGLE_EXTRACTED || total > hard_limit {
                return Err(RustCoreError::Archive(
                    "extracted file exceeded declared or maximum size".into(),
                ));
            }
            if self.committed_bytes.saturating_add(total) > MAX_TOTAL_EXTRACTED {
                return Err(RustCoreError::Archive(
                    "archive exceeds maximum extracted size".into(),
                ));
            }
            writer
                .write_all(&buf[..n])
                .map_err(|e| RustCoreError::Archive(format!("write failed: {e}")))?;
            self.progress.add_bytes(n as u64);
        }
        Ok(total)
    }

    pub fn commit_file(&mut self, staged: StagedFile, written: u64, name: &str) -> Result<()> {
        if self.committed_bytes.saturating_add(written) > MAX_TOTAL_EXTRACTED {
            return Err(RustCoreError::Archive(
                "archive exceeds maximum extracted size".into(),
            ));
        }
        staged.commit()?;
        self.committed_bytes = self.committed_bytes.saturating_add(written);
        self.report.extracted += 1;
        self.report.bytes_written = self.report.bytes_written.saturating_add(written);
        self.advance_progress(name);
        Ok(())
    }
}

fn renamed_candidate(rel: &str, attempt: u64, is_dir: bool) -> String {
    let (parent, name) = match rel.rfind('/') {
        Some(idx) => (&rel[..idx], &rel[idx + 1..]),
        None => ("", rel),
    };
    let new_name = if is_dir {
        format!("{name} ({attempt})")
    } else if let Some(dot) = name.rfind('.') {
        if dot > 0 {
            format!("{} ({attempt}){}", &name[..dot], &name[dot..])
        } else {
            format!("{name} ({attempt})")
        }
    } else {
        format!("{name} ({attempt})")
    };
    if parent.is_empty() {
        new_name
    } else {
        format!("{parent}/{new_name}")
    }
}

pub fn list_entries(path: &str, token: &CancellationToken) -> Result<Vec<ArchiveEntry>> {
    let format = detect_format(path)?;
    list_entries_for_format(path, format, token)
}

pub fn list_entries_for_format(
    path: &str,
    format: ArchiveFormat,
    token: &CancellationToken,
) -> Result<Vec<ArchiveEntry>> {
    let entries = match format {
        ArchiveFormat::Zip => zip_backend::list(path, token)?,
        ArchiveFormat::Tar => tar_backend::list_tar(path, token)?,
        ArchiveFormat::TarGz => tar_backend::list_tar_gz(path, token)?,
        ArchiveFormat::Rar => rar_backend::list(path, token)?,
    };
    if entries.len() > MAX_ARCHIVE_ENTRIES {
        return Err(RustCoreError::LimitReached);
    }
    Ok(entries)
}

pub fn extract_internal(
    archive_path: &str,
    dest_dir: &str,
    entries_filter: Option<HashSet<String>>,
    policy: ConflictPolicy,
    password: Option<String>,
    token: &CancellationToken,
    progress: &OperationProgress,
) -> Result<ExtractionReport> {
    let dest = Path::new(dest_dir);
    ensure_dir(dest)?;
    let format = detect_format(archive_path)?;
    let entries = list_entries_for_format(archive_path, format, token)?;

    // Preflight limits, storage and progress totals.
    let filter_ref = entries_filter.as_ref();
    let mut file_count = 0u64;
    let mut total_bytes = 0u64;
    for (idx, entry) in entries.iter().enumerate() {
        if idx % 256 == 0 {
            token.check()?;
        }
        let clean = sanitize_relative_path(&entry.name)?;
        if let Some(f) = filter_ref {
            if !f.contains(&clean)
                && !f.iter().any(|p| clean.starts_with(&format!("{p}/")))
            {
                continue;
            }
        }
        if entry.is_dir {
            continue;
        }
        if entry.size > MAX_SINGLE_EXTRACTED {
            return Err(RustCoreError::Archive(format!(
                "file exceeds maximum allowed size: {}",
                entry.name
            )));
        }
        file_count += 1;
        total_bytes = total_bytes.saturating_add(entry.size);
        if total_bytes > MAX_TOTAL_EXTRACTED {
            return Err(RustCoreError::LimitReached);
        }
    }
    ensure_available_space(dest, total_bytes)?;
    progress.set_total(file_count);
    progress.set_bytes_total(total_bytes);

    let result = match format {
        ArchiveFormat::Zip => zip_backend::extract(
            archive_path,
            dest,
            policy,
            filter_ref,
            token,
            progress,
        ),
        ArchiveFormat::Tar => tar_backend::extract_tar(
            archive_path,
            dest,
            policy,
            filter_ref,
            token,
            progress,
        ),
        ArchiveFormat::TarGz => tar_backend::extract_tar_gz(
            archive_path,
            dest,
            policy,
            filter_ref,
            token,
            progress,
        ),
        ArchiveFormat::Rar => rar_backend::extract(
            archive_path,
            dest,
            policy,
            filter_ref,
            password.as_deref(),
            token,
            progress,
        ),
    };
    progress.finish();
    result
}

pub fn find_conflicts(archive_path: &str, dest_dir: &str) -> Result<Vec<String>> {
    let dest = Path::new(dest_dir);
    let token = CancellationToken::new();
    let entries = list_entries(archive_path, &token)?;
    let mut conflicts = Vec::new();
    for entry in entries {
        let clean = sanitize_relative_path(&entry.name)?;
        let target = dest.join(&clean);
        match fs::symlink_metadata(&target) {
            Ok(md) => {
                if entry.is_dir && md.is_dir() && !md.file_type().is_symlink() {
                    continue;
                }
                conflicts.push(entry.name);
                if conflicts.len() >= 500 {
                    break;
                }
            }
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(_) => {
                conflicts.push(entry.name);
            }
        }
    }
    Ok(conflicts)
}
