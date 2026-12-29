package com.offline.filemanager.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import uniffi.rust_core.FileCategory

data class FileNameParts(
    val stem: String,
    val extension: String?,
    val stemUtf8Length: Int,
    val extensionUtf8Length: Int,
)

private val COMPOUND_EXTENSIONS = listOf(
    ".tar.gz",
    ".tar.bz2",
    ".tar.xz",
    ".tar.zst",
)

/**
 * Split a display name into a stem and its recognized extension without ever
 * changing the underlying filename. Recognition comes from the existing Rust
 * file-type registry (surfaced as [FileCategory]); compound archive extensions
 * are kept together so `.tar.gz`, `.tar.bz2` and `.tar.xz` stay visible.
 *
 * Hidden files without an extension (`.env`, `.gitignore`) are returned as a
 * single stem. Dotfiles with a real extension (`.config.toml`) keep the
 * leading dot on the stem and expose `.toml` separately.
 */
fun splitFileName(name: String, category: FileCategory?): FileNameParts {
    if (category == null || category == FileCategory.FOLDER || category == FileCategory.UNKNOWN) {
        return FileNameParts(
            stem = name,
            extension = null,
            stemUtf8Length = name.utf8Size(),
            extensionUtf8Length = 0,
        )
    }

    val compound = COMPOUND_EXTENSIONS.firstOrNull { suffix ->
        name.length > suffix.length && name.endsWith(suffix, ignoreCase = true)
    }
    if (compound != null) {
        val dotIndex = name.length - compound.length
        val stem = name.substring(0, dotIndex)
        if (stem.isNotEmpty() && stem.any { it != '.' }) {
            val extension = name.substring(dotIndex)
            return FileNameParts(
                stem = stem,
                extension = extension,
                stemUtf8Length = stem.utf8Size(),
                extensionUtf8Length = extension.utf8Size(),
            )
        }
    }

    // Mirror the Rust registry: ignore leading dots of hidden files when
    // searching for the extension separator, then map the index back.
    val trimmed = name.trimStart('.')
    val leadingDots = name.length - trimmed.length
    val dotIndex = trimmed.lastIndexOf('.')
    if (dotIndex > 0 && dotIndex < trimmed.length - 1) {
        val splitIndex = leadingDots + dotIndex
        val stem = name.substring(0, splitIndex)
        val extension = name.substring(splitIndex)
        if (stem.isNotEmpty()) {
            return FileNameParts(
                stem = stem,
                extension = extension,
                stemUtf8Length = stem.utf8Size(),
                extensionUtf8Length = extension.utf8Size(),
            )
        }
    }

    return FileNameParts(
        stem = name,
        extension = null,
        stemUtf8Length = name.utf8Size(),
        extensionUtf8Length = 0,
    )
}

private fun String.utf8Size(): Int = toByteArray(Charsets.UTF_8).size

/**
 * Extension-preserving filename text. The stem uses
 * [TextOverflow.MiddleEllipsis] while the extension is a separate,
 * non-shrinking text element so it remains visible on narrow screens.
 */
@Composable
fun FileNameText(
    name: String,
    category: FileCategory?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    extensionColor: Color = color.copy(alpha = 0.64f),
) {
    val parts = splitFileName(name, category)
    FileNameText(
        stem = AnnotatedString(parts.stem),
        extension = parts.extension?.let { AnnotatedString(it) },
        style = style,
        color = color,
        modifier = modifier,
        extensionColor = extensionColor,
    )
}

@Composable
fun FileNameText(
    stem: AnnotatedString,
    extension: AnnotatedString?,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    extensionColor: Color = color.copy(alpha = 0.64f),
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stem,
            style = style,
            color = color,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (extension != null) {
            Text(
                text = extension,
                style = style,
                color = extensionColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}
