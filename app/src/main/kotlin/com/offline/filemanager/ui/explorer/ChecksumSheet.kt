package com.offline.filemanager.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offline.filemanager.ui.components.FileNameText
import com.offline.filemanager.ui.components.FileTypeIcon
import com.offline.filemanager.ui.components.categoryLabel
import com.offline.filemanager.ui.components.formatSize
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.Danger
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.SurfaceRaised
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import uniffi.rust_core.CancellationToken
import uniffi.rust_core.ChecksumAlgorithm
import uniffi.rust_core.ChecksumResult
import uniffi.rust_core.ChecksumVerification
import uniffi.rust_core.FileEntry
import uniffi.rust_core.OperationProgress
import uniffi.rust_core.ProgressSnapshot

private enum class ChecksumMode { OPTIONS, GENERATE, VERIFY }

private const val CHECKSUM_HEX_LENGTH = 64

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChecksumSheet(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onGenerate: (
        algorithm: ChecksumAlgorithm,
        token: CancellationToken,
        progress: OperationProgress,
        onResult: (ChecksumResult?, String?) -> Unit,
    ) -> Unit,
    onVerify: (
        algorithm: ChecksumAlgorithm,
        expected: String,
        token: CancellationToken,
        progress: OperationProgress,
        onResult: (ChecksumVerification?, String?) -> Unit,
    ) -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var mode by remember(entry.path) { mutableStateOf(ChecksumMode.OPTIONS) }
    var algorithm by remember(entry.path) { mutableStateOf(ChecksumAlgorithm.SHA256) }
    var expected by remember(entry.path) { mutableStateOf("") }
    var busy by remember(entry.path) { mutableStateOf(false) }
    var userCancelled by remember(entry.path) { mutableStateOf(false) }
    var error by remember(entry.path) { mutableStateOf<String?>(null) }
    var checksumResult by remember(entry.path) { mutableStateOf<ChecksumResult?>(null) }
    var verification by remember(entry.path) { mutableStateOf<ChecksumVerification?>(null) }
    var activeToken by remember(entry.path) { mutableStateOf<CancellationToken?>(null) }
    var activeProgress by remember(entry.path) { mutableStateOf<OperationProgress?>(null) }
    var snapshot by remember(entry.path) { mutableStateOf<ProgressSnapshot?>(null) }

    DisposableEffect(entry.path) {
        onDispose { activeToken?.cancel() }
    }

    LaunchedEffect(busy, activeProgress) {
        val progress = activeProgress
        if (busy && progress != null) {
            while (true) {
                snapshot = progress.snapshot()
                delay(100)
            }
        }
    }

    fun dismiss() {
        activeToken?.cancel()
        onDismiss()
    }

    fun copyText(text: String, label: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
    }

    fun shareChecksum(name: String, alg: ChecksumAlgorithm, checksum: String) {
        val body = "$name\n${algorithmLabel(alg)}: $checksum"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Share checksum"))
        } catch (_: Exception) {
            error = "No app can share this checksum"
        }
    }

    fun startGenerate() {
        if (busy) return
        userCancelled = false
        error = null
        checksumResult = null
        snapshot = null
        val token = CancellationToken()
        val progress = OperationProgress()
        activeToken = token
        activeProgress = progress
        busy = true
        onGenerate(algorithm, token, progress) { result, message ->
            busy = false
            activeToken = null
            activeProgress = null
            snapshot = null
            when {
                userCancelled -> error = null
                message != null -> error = message
                result != null -> checksumResult = result
            }
        }
    }

    fun startVerify() {
        if (busy) return
        val validation = validateChecksumInput(expected)
        if (validation != null) {
            error = validation
            verification = null
            return
        }
        userCancelled = false
        error = null
        verification = null
        snapshot = null
        val token = CancellationToken()
        val progress = OperationProgress()
        activeToken = token
        activeProgress = progress
        busy = true
        onVerify(algorithm, expected.trim(), token, progress) { result, message ->
            busy = false
            activeToken = null
            activeProgress = null
            snapshot = null
            when {
                userCancelled -> error = null
                message != null -> error = message
                result != null -> verification = result
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { dismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Hairline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(bottom = 16.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileTypeIcon(
                    category = entry.category,
                    modifier = Modifier.size(32.dp),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    FileNameText(
                        name = entry.name,
                        category = entry.category,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${categoryLabel(entry.category)} · ${formatSize(entry.size)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }

            HorizontalDivider(color = Hairline)

            when (mode) {
                ChecksumMode.OPTIONS -> {
                    ChecksumOptionRow(
                        title = "Generate Checksum",
                        subtitle = "Calculate the file's SHA-256 or BLAKE3 hash",
                        onClick = {
                            mode = ChecksumMode.GENERATE
                            error = null
                            verification = null
                            checksumResult = null
                        },
                    )
                    ChecksumOptionRow(
                        title = "Verify Checksum",
                        subtitle = "Compare the file against an expected hash",
                        onClick = {
                            mode = ChecksumMode.VERIFY
                            error = null
                            checksumResult = null
                            verification = null
                        },
                    )
                }

                ChecksumMode.GENERATE -> {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                        ChecksumModeHeader(
                            modeLabel = "Generate Checksum",
                            enabled = !busy,
                        ) {
                            mode = ChecksumMode.OPTIONS
                            error = null
                        }
                        Spacer(Modifier.height(10.dp))
                        AlgorithmSelector(
                            selected = algorithm,
                            enabled = !busy,
                            onSelected = {
                                algorithm = it
                                checksumResult = null
                                error = null
                            },
                        )
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { startGenerate() },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Generate Checksum")
                        }

                        if (busy) {
                            Spacer(Modifier.height(14.dp))
                            HashProgress(snapshot = snapshot)
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    userCancelled = true
                                    activeToken?.cancel()
                                },
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("Cancel", color = Danger)
                            }
                        }

                        error?.let { message ->
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                            )
                        }

                        checksumResult?.let { result ->
                            Spacer(Modifier.height(14.dp))
                            ChecksumResultView(
                                label = "${algorithmLabel(result.algorithm)} checksum",
                                checksum = result.checksum,
                                size = result.bytesRead,
                                onCopy = { copyText(result.checksum, "Checksum") },
                                onShare = {
                                    shareChecksum(entry.name, result.algorithm, result.checksum)
                                },
                            )
                        }
                    }
                }

                ChecksumMode.VERIFY -> {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                        ChecksumModeHeader(
                            modeLabel = "Verify Checksum",
                            enabled = !busy,
                        ) {
                            mode = ChecksumMode.OPTIONS
                            error = null
                            verification = null
                        }
                        Spacer(Modifier.height(10.dp))
                        AlgorithmSelector(
                            selected = algorithm,
                            enabled = !busy,
                            onSelected = {
                                algorithm = it
                                verification = null
                                error = null
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = expected,
                            onValueChange = {
                                expected = it
                                error = null
                                verification = null
                            },
                            singleLine = true,
                            enabled = !busy,
                            label = { Text("Expected checksum") },
                            placeholder = { Text("64 hexadecimal characters") },
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Characters,
                            ),
                            isError = error != null && verification == null,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (error != null && verification == null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = error ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = { startVerify() },
                            enabled = !busy && expected.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Verify")
                        }

                        if (busy) {
                            Spacer(Modifier.height(14.dp))
                            HashProgress(snapshot = snapshot)
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = {
                                    userCancelled = true
                                    activeToken?.cancel()
                                },
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            ) {
                                Text("Cancel", color = Danger)
                            }
                        }



                        verification?.let { result ->
                            Spacer(Modifier.height(14.dp))
                            HorizontalDivider(color = Hairline)
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = if (result.matches) "Checksum matches" else "Checksum mismatch",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (result.matches) Accent else Danger,
                            )
                            Spacer(Modifier.height(10.dp))
                            ChecksumResultView(
                                label = "Actual ${algorithmLabel(result.algorithm)} checksum",
                                checksum = result.actual,
                                size = result.bytesRead,
                                onCopy = { copyText(result.actual, "Checksum") },
                                onShare = null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChecksumOptionRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
}

@Composable
private fun ChecksumModeHeader(
    modeLabel: String,
    enabled: Boolean,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack, enabled = enabled) { Text("Back") }
        Spacer(Modifier.width(4.dp))
        Text(
            text = modeLabel,
            style = MaterialTheme.typography.titleSmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun AlgorithmSelector(
    selected: ChecksumAlgorithm,
    enabled: Boolean,
    onSelected: (ChecksumAlgorithm) -> Unit,
) {
    Column {
        Text(
            text = "Algorithm",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ChecksumAlgorithm.SHA256 to "SHA-256", ChecksumAlgorithm.BLAKE3 to "BLAKE3")
                .forEach { (candidate, label) ->
                    FilterChip(
                        selected = selected == candidate,
                        enabled = enabled,
                        onClick = { if (selected != candidate) onSelected(candidate) },
                        label = { Text(label) },
                    )
                }
        }
    }
}

@Composable
private fun HashProgress(snapshot: ProgressSnapshot?) {
    val bytesDone = snapshot?.bytesDone ?: 0uL
    val bytesTotal = snapshot?.bytesTotal ?: 0uL
    val fraction = if (bytesTotal > 0uL) {
        (bytesDone.toFloat() / bytesTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    Column(Modifier.fillMaxWidth()) {
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = Accent,
                trackColor = SurfaceRaised,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = Accent,
                trackColor = SurfaceRaised,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (bytesTotal > 0uL) {
                "${formatSize(bytesDone)} / ${formatSize(bytesTotal)} · " +
                    "${(fraction!! * 100f).toInt()}%"
            } else {
                "Hashing…"
            },
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
    }
}

@Composable
private fun ChecksumResultView(
    label: String,
    checksum: String,
    size: ULong,
    onCopy: () -> Unit,
    onShare: (() -> Unit)?,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
        Spacer(Modifier.height(4.dp))
        SelectionContainer {
            Text(
                text = checksum,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                color = TextPrimary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "Hashed ${formatSize(size)}",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onCopy) { Text("Copy") }
            if (onShare != null) {
                TextButton(onClick = onShare) { Text("Share") }
            }
        }
    }
}

private fun algorithmLabel(algorithm: ChecksumAlgorithm): String = when (algorithm) {
    ChecksumAlgorithm.SHA256 -> "SHA-256"
    ChecksumAlgorithm.BLAKE3 -> "BLAKE3"
}

private fun validateChecksumInput(value: String): String? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return "Enter a checksum"
    if (trimmed.length != CHECKSUM_HEX_LENGTH) {
        return "Checksum must be $CHECKSUM_HEX_LENGTH hexadecimal characters"
    }
    if (!trimmed.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
        return "Checksum must contain only hexadecimal characters (0-9, a-f)"
    }
    return null
}
