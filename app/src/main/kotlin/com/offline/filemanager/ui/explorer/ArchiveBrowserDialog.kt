package com.offline.filemanager.ui.explorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offline.filemanager.ui.components.FileTypeIcon
import com.offline.filemanager.ui.components.formatSize
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import uniffi.rust_core.ArchiveEntry
import uniffi.rust_core.FileCategory

private data class VirtualItem(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: ULong,
)

@Composable
fun ArchiveBrowserDialog(
    archiveName: String,
    entries: List<ArchiveEntry>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    var prefix by remember(archiveName) { mutableStateOf("") }

    val children = remember(entries, prefix) {
        val map = linkedMapOf<String, VirtualItem>()
        for (entry in entries) {
            val rest = if (prefix.isEmpty()) {
                entry.name
            } else {
                if (!entry.name.startsWith("$prefix/")) continue
                entry.name.removePrefix("$prefix/")
            }
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                val folderName = rest.substring(0, slash)
                val folderPath = if (prefix.isEmpty()) folderName else "$prefix/$folderName"
                map.putIfAbsent(
                    folderPath,
                    VirtualItem(folderName, folderPath, isDir = true, size = 0uL),
                )
            } else {
                val path = if (prefix.isEmpty()) entry.name else "$prefix/${entry.name}"
                map[path] = VirtualItem(rest, path, entry.isDir, entry.size)
            }
        }
        map.values.sortedWith(
            compareByDescending<VirtualItem> { it.isDir }
                .thenBy { it.name.lowercase() },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(12.dp),
        ) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (prefix.isNotEmpty()) {
                        IconButton(onClick = {
                            prefix = if (prefix.contains('/')) {
                                prefix.substringBeforeLast('/')
                            } else {
                                ""
                            }
                        }) {
                            Icon(
                                Icons.Default.ArrowBack,
                                contentDescription = "Parent folder",
                                tint = TextPrimary,
                            )
                        }
                    } else {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Close archive",
                                tint = TextPrimary,
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = archiveName,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (prefix.isEmpty()) "Archive root" else prefix,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (prefix.isNotEmpty()) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Close archive",
                                tint = TextPrimary,
                            )
                        }
                    }
                }

                HorizontalDivider(color = Hairline)

                when {
                    loading -> {
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = Accent, strokeWidth = 2.dp)
                        }
                    }

                    error != null -> {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                )
                                Spacer(Modifier.height(10.dp))
                                TextButton(onClick = onRetry) { Text("Retry") }
                            }
                        }
                    }

                    children.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = "Empty folder",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary,
                            )
                        }
                    }

                    else -> {
                        LazyColumn(Modifier.fillMaxSize()) {
                            items(children, key = { it.path }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = item.isDir) {
                                            if (item.isDir) prefix = item.path
                                        }
                                        .padding(horizontal = 16.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FileTypeIcon(
                                        category = if (item.isDir) {
                                            FileCategory.FOLDER
                                        } else {
                                            FileCategory.UNKNOWN
                                        },
                                        modifier = Modifier.size(24.dp),
                                        tint = if (item.isDir) TextPrimary else TextSecondary,
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!item.isDir) {
                                        Text(
                                            text = formatSize(item.size),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = TextSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
