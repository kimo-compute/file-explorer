package com.offline.filemanager.ui.explorer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offline.filemanager.ui.components.displayPath
import com.offline.filemanager.ui.components.formatSize
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.SurfaceRaised
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import kotlinx.coroutines.delay

@Composable
fun OperationProgressDialog(
    operation: OperationState,
    rootPath: String,
    onCancel: () -> Unit,
) {
    var snapshot by remember(operation.token) { mutableStateOf<uniffi.rust_core.ProgressSnapshot?>(null) }

    LaunchedEffect(operation.token) {
        val progress = operation.progress
        if (progress != null) {
            while (true) {
                snapshot = progress.snapshot()
                delay(100)
            }
        }
    }

    val snap = snapshot
    val processed: Long
    val total: Long
    val bytesDone: ULong
    val bytesTotal: ULong
    val current: String
    if (snap != null) {
        processed = snap.processed.toLong()
        total = snap.total.toLong()
        bytesDone = snap.bytesDone
        bytesTotal = snap.bytesTotal
        current = snap.current
    } else {
        processed = operation.processed.toLong()
        total = operation.total.toLong()
        bytesDone = 0uL
        bytesTotal = 0uL
        current = ""
    }
    val fraction: Float? = when {
        total > 0L -> (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        bytesTotal > 0uL -> (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
        else -> null
    }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    text = operation.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val destination = operation.destination
                if (destination != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Destination: ${displayPath(destination, rootPath)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = Accent,
                        trackColor = SurfaceRaised,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = Accent,
                        trackColor = SurfaceRaised,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = if (total > 0L) {
                        "Files processed: $processed / $total"
                    } else {
                        "Files processed: $processed"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                )
                if (fraction != null) {
                    Text(
                        text = "Progress: ${(fraction * 100f).toInt()}%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                    )
                }
                if (bytesTotal > 0uL) {
                    Text(
                        text = "${formatSize(bytesDone)} / ${formatSize(bytesTotal)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                if (current.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = current,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}
