package com.offline.filemanager.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import uniffi.rust_core.FileEntry

/** Fixed slot size so rows never change height when a thumbnail arrives. */
val ThumbnailSlotSize = 40.dp

private val FallbackIconSize = 28.dp
private val ThumbnailCornerRadius = RoundedCornerShape(6.dp)

/**
 * Displays a small square thumbnail for images and APKs, falling back to the
 * existing monochrome file-type glyph until the bitmap is ready (or when the
 * file cannot be decoded). Requests are lazy: only rows that are actually
 * composed by the list ask for a thumbnail.
 */
@Composable
fun FileThumbnail(
    entry: FileEntry,
    loader: ThumbnailLoader,
    modifier: Modifier = Modifier,
    tint: Color,
) {
    val supported = loader.supports(entry)
    if (!supported) {
        Box(modifier = modifier.size(ThumbnailSlotSize), contentAlignment = Alignment.Center) {
            FileTypeIcon(
                category = entry.category,
                modifier = Modifier.size(FallbackIconSize),
                tint = tint,
            )
        }
        return
    }

    val key = remember(entry.path, entry.modified, entry.size) { loader.keyOf(entry) }
    val targetSizePx = with(LocalDensity.current) {
        ThumbnailSlotSize.roundToPx().coerceIn(32, 192)
    }

    val bitmap by produceState<Bitmap?>(
        initialValue = loader.peek(key),
        key1 = key,
        key2 = targetSizePx,
    ) {
        value = loader.peek(key)
        if (value == null && !loader.isFailed(key)) {
            value = try {
                loader.load(entry, key, targetSizePx)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
    }

    Box(modifier = modifier.size(ThumbnailSlotSize), contentAlignment = Alignment.Center) {
        val thumbnail = bitmap
        if (thumbnail != null) {
            val imageBitmap = remember(thumbnail) { thumbnail.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(ThumbnailCornerRadius),
            )
        } else {
            FileTypeIcon(
                category = entry.category,
                modifier = Modifier.size(FallbackIconSize),
                tint = tint,
            )
        }
    }
}
