//! Lightweight extension-based file type registry.
//! Deliberately content-agnostic: we never read file bytes to classify.

/// Categories used by the UI to pick an icon and a label.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FileCategory {
    Folder,
    Image,
    Document,
    Audio,
    Video,
    Archive,
    Source,
    Text,
    AndroidPackage,
    Unknown,
}

impl FileCategory {
    /// Short human label, e.g. "Image", "PDF document".
    pub fn label(&self) -> &'static str {
        match self {
            FileCategory::Folder => "Folder",
            FileCategory::Image => "Image",
            FileCategory::Document => "Document",
            FileCategory::Audio => "Audio",
            FileCategory::Video => "Video",
            FileCategory::Archive => "Archive",
            FileCategory::Source => "Source code",
            FileCategory::Text => "Text",
            FileCategory::AndroidPackage => "Android package",
            FileCategory::Unknown => "File",
        }
    }
}

/// Extract the extension of `name`, lowercased for matching.
/// Returns a Cow: no allocation when the extension is already lowercase.
fn extension(name: &str) -> Option<std::borrow::Cow<'_, str>> {
    // Ignore leading dots of hidden files like ".gitignore" when looking
    // for the extension dot, but keep the original slice offsets correct.
    let trimmed = name.trim_start_matches('.');
    let offset = name.len() - trimmed.len();
    match trimmed.rfind('.') {
        Some(idx) if idx + 1 < trimmed.len() => {
            let ext = &name[offset + idx + 1..];
            if ext.bytes().any(|b| b.is_ascii_uppercase()) {
                Some(std::borrow::Cow::Owned(ext.to_ascii_lowercase()))
            } else {
                Some(std::borrow::Cow::Borrowed(ext))
            }
        }
        _ => None,
    }
}

/// Classify a directory entry by extension only.
pub fn category_for(name: &str, is_dir: bool) -> FileCategory {
    if is_dir {
        return FileCategory::Folder;
    }
    let Some(ext) = extension(name) else {
        return FileCategory::Unknown;
    };
    match ext.as_ref() {
        "jpg" | "jpeg" | "png" | "gif" | "webp" | "bmp" | "heic" | "heif"
        | "svg" | "ico" | "avif" | "tif" | "tiff" | "dng" => FileCategory::Image,

        "mp3" | "flac" | "ogg" | "oga" | "wav" | "m4a" | "aac" | "opus" | "wma"
        | "mid" | "midi" | "amr" => FileCategory::Audio,

        "mp4" | "mkv" | "avi" | "mov" | "webm" | "m4v" | "3gp" | "flv" | "wmv" => {
            FileCategory::Video
        }

        "zip" | "tar" | "gz" | "tgz" | "bz2" | "xz" | "7z" | "rar" | "iso"
        | "zst" => FileCategory::Archive,

        "apk" | "aab" | "apks" | "xapk" => FileCategory::AndroidPackage,

        "rs" | "kt" | "kts" | "java" | "c" | "h" | "cpp" | "cc" | "hpp" | "cs"
        | "go" | "py" | "rb" | "swift" | "m" | "js" | "ts" | "jsx" | "tsx"
        | "php" | "sh" | "bash" | "zsh" | "sql" | "lua" | "dart" | "html"
        | "htm" | "css" | "xml" | "yml" | "yaml" | "toml" | "json" | "gradle"
        | "vue" | "scala" | "pl" | "pm" => FileCategory::Source,

        "txt" | "md" | "markdown" | "log" | "csv" | "rtf" | "tex" | "org"
        | "ini" | "cfg" | "conf" | "properties" => FileCategory::Text,

        "pdf" | "doc" | "docx" | "xls" | "xlsx" | "ppt" | "pptx" | "odt"
        | "ods" | "odp" | "epub" | "mobi" | "djvu" => FileCategory::Document,

        _ => FileCategory::Unknown,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classifies_common_extensions() {
        assert_eq!(category_for("photo.JPG", false), FileCategory::Image);
        assert_eq!(category_for("song.mp3", false), FileCategory::Audio);
        assert_eq!(category_for("movie.mkv", false), FileCategory::Video);
        assert_eq!(category_for("backup.tar.gz", false), FileCategory::Archive);
        assert_eq!(category_for("app-release.apk", false), FileCategory::AndroidPackage);
        assert_eq!(category_for("main.rs", false), FileCategory::Source);
        assert_eq!(category_for("notes.txt", false), FileCategory::Text);
        assert_eq!(category_for("paper.pdf", false), FileCategory::Document);
        assert_eq!(category_for("mystery", false), FileCategory::Unknown);
        assert_eq!(category_for("anything", true), FileCategory::Folder);
    }

    #[test]
    fn hidden_files_are_classified_by_full_name() {
        // ".gitignore" has no extension; ".bashrc" neither.
        assert_eq!(category_for(".gitignore", false), FileCategory::Unknown);
        assert_eq!(category_for(".config.toml", false), FileCategory::Source);
    }

    #[test]
    fn dotfiles_with_double_ext() {
        assert_eq!(category_for(".env.json", false), FileCategory::Source);
    }
}