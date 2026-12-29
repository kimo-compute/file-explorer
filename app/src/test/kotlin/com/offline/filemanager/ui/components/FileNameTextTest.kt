package com.offline.filemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.rust_core.FileCategory

class FileNameTextTest {
    private fun parts(name: String, category: FileCategory) = splitFileName(name, category)

    private fun assertReconstructs(name: String, category: FileCategory) {
        val split = parts(name, category)
        assertEquals(name, split.stem + (split.extension ?: ""))
        assertEquals(name.toByteArray(Charsets.UTF_8).size, split.stemUtf8Length + split.extensionUtf8Length)
    }

    @Test
    fun splitsRecognizedExtension() {
        val result = parts("a_very_long_document_name_that_needs_truncation.pdf", FileCategory.DOCUMENT)
        assertEquals("a_very_long_document_name_that_needs_truncation", result.stem)
        assertEquals(".pdf", result.extension)
        assertReconstructs("a_very_long_document_name_that_needs_truncation.pdf", FileCategory.DOCUMENT)
    }

    @Test
    fun preservesExtensionCase() {
        val result = parts("Holiday.Photo.JPG", FileCategory.IMAGE)
        assertEquals("Holiday.Photo", result.stem)
        assertEquals(".JPG", result.extension)
    }

    @Test
    fun keepsCompoundArchiveExtensionsTogether() {
        for (suffix in listOf(".tar.gz", ".tar.bz2", ".tar.xz")) {
            val name = "backup_2026_01_01$suffix"
            val result = parts(name, FileCategory.ARCHIVE)
            assertEquals("backup_2026_01_01", result.stem)
            assertEquals(suffix, result.extension)
            assertReconstructs(name, FileCategory.ARCHIVE)
        }
    }

    @Test
    fun compoundExtensionIsCaseInsensitive() {
        val result = parts("backup.TAR.GZ", FileCategory.ARCHIVE)
        assertEquals("backup", result.stem)
        assertEquals(".TAR.GZ", result.extension)
    }

    @Test
    fun hiddenFileWithoutExtensionStaysWhole() {
        val result = parts(".env", FileCategory.UNKNOWN)
        assertEquals(".env", result.stem)
        assertNull(result.extension)
    }

    @Test
    fun hiddenFileWithExtensionSplitsAtLastDot() {
        val result = parts(".config.toml", FileCategory.SOURCE)
        assertEquals(".config", result.stem)
        assertEquals(".toml", result.extension)
        assertReconstructs(".config.toml", FileCategory.SOURCE)
    }

    @Test
    fun hiddenFileWithDoubleExtension() {
        val result = parts(".env.json", FileCategory.SOURCE)
        assertEquals(".env", result.stem)
        assertEquals(".json", result.extension)
    }

    @Test
    fun filenameWithoutExtensionStaysWhole() {
        val result = parts("README", FileCategory.UNKNOWN)
        assertEquals("README", result.stem)
        assertNull(result.extension)
    }

    @Test
    fun unknownExtensionStaysWhole() {
        val result = parts("data.unknownext", FileCategory.UNKNOWN)
        assertEquals("data.unknownext", result.stem)
        assertNull(result.extension)
    }

    @Test
    fun folderNameIsNeverSplit() {
        val result = parts("release.build.folder", FileCategory.FOLDER)
        assertEquals("release.build.folder", result.stem)
        assertNull(result.extension)
    }

    @Test
    fun trailingDotIsNotAnExtension() {
        val result = parts("notes.", FileCategory.UNKNOWN)
        assertEquals("notes.", result.stem)
        assertNull(result.extension)
    }

    @Test
    fun utf8ByteOffsetsMatchSearchHighlighting() {
        val name = "résumé_very_long_name.pdf"
        val result = parts(name, FileCategory.DOCUMENT)
        assertEquals(".pdf", result.extension)
        assertEquals("résumé_very_long_name", result.stem)
        assertEquals(name.toByteArray(Charsets.UTF_8).size, result.stemUtf8Length + result.extensionUtf8Length)
        assertTrue(result.stemUtf8Length > result.stem.length)
    }
}
