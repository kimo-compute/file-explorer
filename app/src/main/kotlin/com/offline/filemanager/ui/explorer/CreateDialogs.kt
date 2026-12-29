package com.offline.filemanager.ui.explorer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offline.filemanager.ui.components.FileTypeIcon
import com.offline.filemanager.ui.components.categoryLabel
import com.offline.filemanager.ui.components.displayPath
import com.offline.filemanager.ui.components.formatDate
import com.offline.filemanager.ui.components.formatSize
import com.offline.filemanager.ui.components.parentPath
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.Danger
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.TextSecondary
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import uniffi.rust_core.FileCategory
import uniffi.rust_core.FileEntry

enum class CreateKind { FOLDER, FILE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateBottomSheet(
    onDismiss: () -> Unit,
    onNewFolder: () -> Unit,
    onNewFile: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = Hairline) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp),
        ) {
            Text(
                text = "Create",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            CreateOptionRow(
                title = "New folder",
                subtitle = "Create an empty folder in this location",
                onClick = onNewFolder,
            )
            CreateOptionRow(
                title = "New file",
                subtitle = "Create an empty file, e.g. notes.txt",
                onClick = onNewFile,
            )
        }
    }
}

@Composable
private fun CreateOptionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
}

@Composable
fun CreateNameDialog(
    kind: CreateKind,
    onDismiss: () -> Unit,
    onCreate: (String, (String?) -> Unit) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val submit: () -> Unit = {
        if (name.isBlank()) {
            error = "Enter a name"
        } else if (!busy) {
            busy = true
            error = null
            onCreate(name) { message ->
                busy = false
                if (message != null) error = message else onDismiss()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                text = if (kind == CreateKind.FOLDER) "New folder" else "New file",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    singleLine = true,
                    enabled = !busy,
                    label = {
                        Text(if (kind == CreateKind.FOLDER) "Folder name" else "File name")
                    },
                    placeholder = {
                        Text(if (kind == CreateKind.FOLDER) "e.g. Documents" else "e.g. notes.txt")
                    },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = !busy && name.isNotBlank()) {
                Text(if (busy) "Creating…" else "Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
fun RenameDialog(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onRename: (String, (String?) -> Unit) -> Unit,
) {
    var name by remember(entry.path) { mutableStateOf(entry.name) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val submit: () -> Unit = {
        if (name.isBlank()) {
            error = "Enter a name"
        } else if (name == entry.name) {
            onDismiss()
        } else if (!busy) {
            busy = true
            error = null
            onRename(name) { message ->
                busy = false
                if (message != null) error = message else onDismiss()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        title = { Text("Rename", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    singleLine = true,
                    enabled = !busy,
                    label = { Text("New name") },
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = !busy && name.isNotBlank()) {
                Text(if (busy) "Renaming…" else "Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
fun DeleteConfirmDialog(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onDelete: ((String?) -> Unit) -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        title = { Text("Delete permanently?", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                Text(
                    text = "“${entry.name}” will be permanently deleted.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (entry.isDir) {
                        "The folder and everything inside it will be removed. There is no recycle bin and this cannot be undone."
                    } else {
                        "There is no recycle bin and this cannot be undone."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = error ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!busy) {
                        busy = true
                        error = null
                        onDelete { message ->
                            busy = false
                            if (message != null) error = message else onDismiss()
                        }
                    }
                },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = Danger,
                    disabledContentColor = Danger.copy(alpha = 0.38f),
                ),
            ) {
                Text(
                    text = if (busy) "Deleting…" else "Delete permanently",
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
        },
    )
}

@Composable
fun PropertiesDialog(
    entry: FileEntry,
    rootPath: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        title = { Text("Properties", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column {
                PropertyRow("Name", entry.name)
                PropertyRow("Location", displayPath(parentPath(entry.path), rootPath))
                PropertyRow("Path", entry.path)
                PropertyRow(
                    "Type",
                    if (entry.isDir) "Folder" else categoryLabel(entry.category),
                )
                PropertyRow(
                    "Size",
                    if (entry.isDir) "—" else formatSize(entry.size),
                )
                PropertyRow("Modified", formatDate(entry.modified))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

data class TransferRequest(
    val entry: FileEntry,
    val isMove: Boolean,
)

@Composable
fun DestinationPickerDialog(
    request: TransferRequest,
    rootPath: String,
    listFolders: (String, (List<FileEntry>?, String?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String, (String?) -> Unit) -> Unit,
) {
    var currentPath by remember { mutableStateOf(rootPath) }
    var folders by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var opError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentPath) {
        val path = currentPath
        loading = true
        loadError = null
        listFolders(path) { result, error ->
            if (currentPath != path) return@listFolders
            loading = false
            if (error != null) {
                folders = emptyList()
                loadError = error
            } else {
                folders = result ?: emptyList()
            }
        }
    }

    val invalidTarget = request.entry.isDir &&
        (currentPath == request.entry.path || currentPath.startsWith(request.entry.path + "/"))

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
                .heightIn(max = 600.dp),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(
                    text = if (request.isMove) "Move to" else "Copy to",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${request.entry.name}  →  ${displayPath(currentPath, rootPath)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (currentPath != rootPath) {
                        TextButton(
                            onClick = { currentPath = parentPath(currentPath) },
                            enabled = !busy,
                        ) { Text("Up") }
                    }
                    Spacer(Modifier.weight(1f))
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Accent,
                        )
                    }
                }

                HorizontalDivider(color = Hairline)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 300.dp),
                ) {
                    when {
                        loadError != null -> {
                            Text(
                                text = loadError ?: "",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(16.dp),
                            )
                        }

                        folders.isEmpty() && !loading -> {
                            Text(
                                text = "No subfolders",
                                color = TextSecondary,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(16.dp),
                            )
                        }

                        else -> {
                            LazyColumn(Modifier.fillMaxWidth()) {
                                items(folders, key = { it.path }) { folder ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !busy) { currentPath = folder.path }
                                            .padding(vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        FileTypeIcon(
                                            category = FileCategory.FOLDER,
                                            modifier = Modifier.size(22.dp),
                                            tint = TextSecondary,
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Text(
                                            text = folder.name,
                                            style = MaterialTheme.typography.bodyLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (invalidTarget) {
                    Text(
                        text = "Choose a folder outside “${request.entry.name}”",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (opError != null) {
                    Text(
                        text = opError ?: "",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (!busy) {
                                busy = true
                                opError = null
                                onConfirm(currentPath) { message ->
                                    busy = false
                                    if (message != null) opError = message else onDismiss()
                                }
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        enabled = !busy && !loading && !invalidTarget,
                    ) {
                        Text(
                            text = when {
                                busy && request.isMove -> "Moving…"
                                busy -> "Copying…"
                                request.isMove -> "Move here"
                                else -> "Copy here"
                            },
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}
