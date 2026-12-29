package com.offline.filemanager.ui.explorer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.offline.filemanager.platform.FileOpener
import com.offline.filemanager.ui.components.FileNameText
import com.offline.filemanager.ui.components.FileThumbnail
import com.offline.filemanager.ui.components.ThumbnailLoader
import com.offline.filemanager.ui.components.displayPath
import com.offline.filemanager.ui.components.folderName
import com.offline.filemanager.ui.components.formatGigabytes
import com.offline.filemanager.ui.components.secondaryInfo
import com.offline.filemanager.ui.components.sortLabel
import com.offline.filemanager.ui.components.sortShortLabel
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.AccentContainer
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.SurfaceRaised
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import kotlin.math.abs
import uniffi.rust_core.ArchiveEntry
import uniffi.rust_core.ConflictPolicy
import uniffi.rust_core.FileEntry
import uniffi.rust_core.SortKey

private data class PendingExtract(
    val archivePath: String,
    val destDir: String,
    val conflicts: List<String>,
)

/** Mutually exclusive row gesture states used for axis arbitration. */
private enum class RowGestureState {
    Idle,
    HorizontalDrag,
    VerticalScroll,
    LongPress,
    Ignored,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(
    viewModel: ExplorerViewModel,
    onOpenSearch: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val rootPath = viewModel.rootPath
    val context = LocalContext.current
    val thumbnailLoader = remember(context) { ThumbnailLoader(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(thumbnailLoader) {
        onDispose { thumbnailLoader.close() }
    }
    DisposableEffect(lifecycleOwner, thumbnailLoader) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) thumbnailLoader.clearCache()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        rememberTopAppBarState(),
    )

    var expanded by remember { mutableStateOf(false) }
    var sheetEntry by remember { mutableStateOf<FileEntry?>(null) }
    var createSheetVisible by remember { mutableStateOf(false) }
    var createKind by remember { mutableStateOf<CreateKind?>(null) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<FileEntry?>(null) }
    var propertiesTarget by remember { mutableStateOf<FileEntry?>(null) }
    var checksumTarget by remember { mutableStateOf<FileEntry?>(null) }
    var transferRequest by remember { mutableStateOf<TransferRequest?>(null) }
    var batchSheetVisible by remember { mutableStateOf(false) }
    var archiveCreateTargets by remember { mutableStateOf<List<FileEntry>?>(null) }
    var batchDeleteTargets by remember { mutableStateOf<List<FileEntry>?>(null) }
    var batchMoveTargets by remember { mutableStateOf<List<FileEntry>?>(null) }
    var extractDestinationPath by remember { mutableStateOf<String?>(null) }
    var pendingExtract by remember { mutableStateOf<PendingExtract?>(null) }
    var archiveBrowseTarget by remember { mutableStateOf<FileEntry?>(null) }
    var archiveEntries by remember { mutableStateOf<List<ArchiveEntry>>(emptyList()) }
    var archiveLoading by remember { mutableStateOf(false) }
    var archiveError by remember { mutableStateOf<String?>(null) }
    val selected = state.selectedPaths
    val selectionActive = selected.isNotEmpty()

    LaunchedEffect(Unit) { viewModel.start() }

    LaunchedEffect(state.currentPath) {
        thumbnailLoader.onFolderChanged(state.currentPath)
        scrollBehavior.state.heightOffset = 0f
        if (state.highlightedPath == null) {
            listState.scrollToItem(0)
        }
    }

    LaunchedEffect(state.error, state.entries) {
        val error = state.error
        if (error != null && state.entries.isNotEmpty()) {
            snackbarHostState.showSnackbar(error)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.highlightedPath, state.entries) {
        val target = state.highlightedPath ?: return@LaunchedEffect
        val index = state.entries.indexOfFirst { it.path == target }
        if (index >= 0) listState.animateScrollToItem(index)
    }

    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice)
        viewModel.clearNotice()
    }

    LaunchedEffect(selectionActive) {
        if (selectionActive) expanded = false
    }

    fun showMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    fun openArchiveBrowser(entry: FileEntry) {
        archiveBrowseTarget = entry
        archiveEntries = emptyList()
        archiveError = null
        archiveLoading = true
        viewModel.listArchiveEntries(entry.path) { list, error ->
            archiveLoading = false
            if (error != null) {
                archiveEntries = emptyList()
                archiveError = error
            } else {
                archiveEntries = list ?: emptyList()
            }
        }
    }

    fun requestExtract(archivePath: String, destDir: String) {
        viewModel.findArchiveConflicts(archivePath, destDir) { conflicts, error ->
            if (error != null) {
                showMessage(error)
            } else if (conflicts.isNullOrEmpty()) {
                viewModel.extractArchive(archivePath, destDir, ConflictPolicy.FAIL)
            } else {
                pendingExtract = PendingExtract(archivePath, destDir, conflicts)
            }
        }
    }

    fun openEntry(entry: FileEntry) {
        if (entry.isDir) {
            viewModel.navigateTo(entry.path)
        } else {
            try {
                FileOpener.open(context, entry)
            } catch (_: Exception) {
                showMessage("No app can open this file")
            }
        }
    }

    fun shareEntry(entry: FileEntry) {
        try {
            FileOpener.share(context, entry)
        } catch (_: Exception) {
            showMessage("No app can share this file")
        }
    }

    BackHandler(
        enabled = state.operation != null || expanded || sheetEntry != null ||
            batchSheetVisible || createSheetVisible || createKind != null ||
            renameTarget != null || deleteTarget != null || propertiesTarget != null ||
            checksumTarget != null ||
            transferRequest != null || archiveCreateTargets != null ||
            batchDeleteTargets != null || batchMoveTargets != null ||
            extractDestinationPath != null || pendingExtract != null ||
            archiveBrowseTarget != null || state.failureReport != null ||
            selectionActive || state.currentPath != rootPath,
    ) {
        when {
            state.operation != null -> Unit
            sheetEntry != null -> sheetEntry = null
            batchSheetVisible -> batchSheetVisible = false
            createKind != null -> createKind = null
            createSheetVisible -> createSheetVisible = false
            renameTarget != null -> renameTarget = null
            deleteTarget != null -> deleteTarget = null
            propertiesTarget != null -> propertiesTarget = null
            checksumTarget != null -> checksumTarget = null
            transferRequest != null -> transferRequest = null
            archiveCreateTargets != null -> archiveCreateTargets = null
            batchDeleteTargets != null -> batchDeleteTargets = null
            batchMoveTargets != null -> batchMoveTargets = null
            extractDestinationPath != null -> extractDestinationPath = null
            pendingExtract != null -> pendingExtract = null
            archiveBrowseTarget != null -> archiveBrowseTarget = null
            state.failureReport != null -> viewModel.dismissFailureReport()
            else -> if (expanded) {
                expanded = false
            } else if (selectionActive) {
                viewModel.clearSelection()
            } else if (state.currentPath != rootPath) {
                viewModel.navigateUp()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = SurfaceRaised,
                        contentColor = TextPrimary,
                        actionColor = Accent,
                        shape = RoundedCornerShape(12.dp),
                    )
                }
            },
            topBar = {
                if (selectionActive) {
                    SelectionHeader(
                        allSelected = state.entries.isNotEmpty() &&
                            state.entries.all { it.path in selected },
                        selectedCount = selected.size,
                        onToggleAll = viewModel::toggleSelectAll,
                        onCancel = viewModel::clearSelection,
                    )
                } else if (state.currentPath == rootPath) {
                    RootLargeHeader(
                        state = state,
                        scrollBehavior = scrollBehavior,
                        onSortSelected = viewModel::setSortKey,
                        onShowHiddenToggle = viewModel::setShowHidden,
                    )
                } else {
                    ExplorerHeader(
                        state = state,
                        rootPath = rootPath,
                        onNavigateUp = viewModel::navigateUp,
                        onSortSelected = viewModel::setSortKey,
                        onShowHiddenToggle = viewModel::setShowHidden,
                    )
                }
            },
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when {
                    state.isLoading && state.entries.isEmpty() -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.CircularProgressIndicator(
                                color = Accent,
                                strokeWidth = 2.dp,
                            )
                        }
                    }

                    state.error != null && state.entries.isEmpty() -> {
                        ErrorState(
                            message = state.error ?: "",
                            onRetry = viewModel::refresh,
                        )
                    }

                    state.entries.isEmpty() -> EmptyState()

                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (state.currentPath == rootPath) {
                                        Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                                    } else {
                                        Modifier
                                    },
                                ),
                            contentPadding = PaddingValues(bottom = 140.dp),
                        ) {
                            items(state.entries, key = { it.path }) { entry ->
                                val entrySelected = entry.path in selected
                                EntryRow(
                                    entry = entry,
                                    thumbnailLoader = thumbnailLoader,
                                    highlighted = entry.path == state.highlightedPath,
                                    selected = entrySelected,
                                    onClick = {
                                        if (selectionActive) {
                                            viewModel.toggleSelection(entry.path)
                                        } else {
                                            openEntry(entry)
                                        }
                                    },
                                    onLongPress = {
                                        expanded = false
                                        if (selectionActive) {
                                            viewModel.toggleSelection(entry.path)
                                        } else {
                                            viewModel.enterSelection(entry.path)
                                        }
                                    },
                                    onSwipeLeft = {
                                        expanded = false
                                        if (selectionActive) {
                                            // In selection mode a swipe anywhere opens the batch
                                            // sheet for every selected item, not the swiped row.
                                            sheetEntry = null
                                            batchSheetVisible = true
                                        } else {
                                            batchSheetVisible = false
                                            sheetEntry = entry
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                if (state.isRefreshing || state.operationInProgress != null) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter),
                        color = Accent,
                        trackColor = Color.Transparent,
                    )
                }
            }
        }

        if (!selectionActive) {
            // Tap-outside scrim for the expanded floating action menu.
            if (expanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { expanded = false })
                        },
                )
            }

            // Compact diagonal/fan-shaped secondary actions, bottom-right.
            AnimatedVisibility(
                visible = expanded,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 108.dp, bottom = 44.dp),
                enter = fadeIn() + scaleIn(initialScale = 0.7f, transformOrigin = TransformOrigin(1f, 1f)),
                exit = fadeOut() + scaleOut(targetScale = 0.7f, transformOrigin = TransformOrigin(1f, 1f)),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        expanded = false
                        onOpenSearch()
                    },
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Search")
                }
            }

            AnimatedVisibility(
                visible = expanded,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 52.dp, bottom = 108.dp),
                enter = fadeIn() + scaleIn(initialScale = 0.7f, transformOrigin = TransformOrigin(1f, 1f)),
                exit = fadeOut() + scaleOut(targetScale = 0.7f, transformOrigin = TransformOrigin(1f, 1f)),
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        expanded = false
                        createSheetVisible = true
                    },
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Icon(Icons.Default.Create, contentDescription = "Create")
                }
            }

            val rotation by animateFloatAsState(
                targetValue = if (expanded) 45f else 0f,
                label = "fabRotation",
            )
            FloatingActionButton(
                onClick = { expanded = !expanded },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(20.dp)
                    .size(56.dp)
                    .graphicsLayer { rotationZ = rotation },
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = if (expanded) "Close actions" else "Actions",
                )
            }
        }

        // Contextual action sheet (opened by left swipe or long press).
        sheetEntry?.let { entry ->
            ContextActionSheet(
                entry = entry,
                onDismiss = { sheetEntry = null },
                onAction = { capability ->
                    when (capability) {
                        ActionCapability.OPEN -> {
                            sheetEntry = null
                            openEntry(entry)
                        }

                        ActionCapability.SHARE -> {
                            sheetEntry = null
                            shareEntry(entry)
                        }

                        ActionCapability.RENAME -> {
                            sheetEntry = null
                            renameTarget = entry
                        }

                        ActionCapability.COPY -> {
                            sheetEntry = null
                            transferRequest = TransferRequest(entry, isMove = false)
                        }

                        ActionCapability.MOVE -> {
                            sheetEntry = null
                            transferRequest = TransferRequest(entry, isMove = true)
                        }

                        ActionCapability.COMPRESS -> {
                            sheetEntry = null
                            archiveCreateTargets = listOf(entry)
                        }

                        ActionCapability.CHECKSUM -> {
                            sheetEntry = null
                            checksumTarget = entry
                        }

                        ActionCapability.PROPERTIES -> {
                            sheetEntry = null
                            propertiesTarget = entry
                        }

                        ActionCapability.BROWSE_ARCHIVE -> {
                            sheetEntry = null
                            openArchiveBrowser(entry)
                        }

                        ActionCapability.EXTRACT_HERE -> {
                            sheetEntry = null
                            requestExtract(entry.path, state.currentPath)
                        }

                        ActionCapability.EXTRACT_TO -> {
                            sheetEntry = null
                            extractDestinationPath = entry.path
                        }

                        ActionCapability.DELETE -> {
                            sheetEntry = null
                            deleteTarget = entry
                        }
                    }
                },
            )
        }

        if (createSheetVisible) {
            CreateBottomSheet(
                onDismiss = { createSheetVisible = false },
                onNewFolder = {
                    createSheetVisible = false
                    createKind = CreateKind.FOLDER
                },
                onNewFile = {
                    createSheetVisible = false
                    createKind = CreateKind.FILE
                },
            )
        }

        createKind?.let { kind ->
            CreateNameDialog(
                kind = kind,
                onDismiss = { createKind = null },
                onCreate = { name, callback ->
                    if (kind == CreateKind.FOLDER) {
                        viewModel.createFolder(name, callback)
                    } else {
                        viewModel.createFile(name, callback)
                    }
                },
            )
        }

        renameTarget?.let { entry ->
            RenameDialog(
                entry = entry,
                onDismiss = { renameTarget = null },
                onRename = { newName, callback ->
                    viewModel.renameEntry(entry, newName, callback)
                },
            )
        }

        deleteTarget?.let { entry ->
            DeleteConfirmDialog(
                entry = entry,
                onDismiss = { deleteTarget = null },
                onDelete = { callback -> viewModel.deleteEntry(entry, callback) },
            )
        }

        propertiesTarget?.let { entry ->
            PropertiesDialog(
                entry = entry,
                rootPath = rootPath,
                onDismiss = { propertiesTarget = null },
            )
        }

        checksumTarget?.let { entry ->
            ChecksumSheet(
                entry = entry,
                onDismiss = { checksumTarget = null },
                onGenerate = { algorithm, token, progress, callback ->
                    viewModel.computeChecksum(entry, algorithm, token, progress, callback)
                },
                onVerify = { algorithm, expected, token, progress, callback ->
                    viewModel.verifyChecksum(entry, algorithm, expected, token, progress, callback)
                },
            )
        }

        transferRequest?.let { request ->
            DestinationPickerDialog(
                request = request,
                rootPath = rootPath,
                listFolders = { path, callback -> viewModel.listFolders(path, callback) },
                onDismiss = { transferRequest = null },
                onConfirm = { destination, callback ->
                    if (request.isMove) {
                        viewModel.moveEntry(request.entry, destination, callback)
                    } else {
                        viewModel.copyEntry(request.entry, destination, callback)
                    }
                },
            )
        }

        val selectedEntries = state.entries.filter { it.path in selected }
        if (batchSheetVisible && selectedEntries.isNotEmpty()) {
            BatchActionSheet(
                selectedCount = selectedEntries.size,
                onDismiss = { batchSheetVisible = false },
                onCompress = {
                    batchSheetVisible = false
                    archiveCreateTargets = selectedEntries
                },
                onMove = {
                    batchSheetVisible = false
                    batchMoveTargets = selectedEntries
                },
                onDelete = {
                    batchSheetVisible = false
                    batchDeleteTargets = selectedEntries
                },
            )
        }

        archiveCreateTargets?.let { targets ->
            CreateArchiveDialog(
                sources = targets,
                directoryLabel = displayPath(state.currentPath, rootPath),
                onDismiss = { archiveCreateTargets = null },
                onCreate = { name, format, compression ->
                    archiveCreateTargets = null
                    viewModel.createArchive(targets, name, format, compression)
                },
            )
        }

        batchDeleteTargets?.let { targets ->
            BatchDeleteConfirmDialog(
                entries = targets,
                onDismiss = { batchDeleteTargets = null },
                onConfirm = {
                    batchDeleteTargets = null
                    viewModel.deleteEntries(targets)
                },
            )
        }

        batchMoveTargets?.let { targets ->
            FolderPickerDialog(
                title = "Move to",
                rootPath = rootPath,
                listFolders = { path, callback -> viewModel.listFolders(path, callback) },
                confirmLabel = "Move here",
                busyLabel = "Moving…",
                subtitleFor = { path ->
                    "${targets.size} item(s)  →  ${displayPath(path, rootPath)}"
                },
                validateTarget = { path ->
                    when {
                        path == state.currentPath -> "Items are already in this folder"
                        targets.any {
                            it.isDir && (path == it.path || path.startsWith(it.path + "/"))
                        } -> "Choose a folder outside the selected folders"
                        else -> null
                    }
                },
                onDismiss = { batchMoveTargets = null },
                onConfirm = { destination, callback ->
                    viewModel.moveEntries(targets, destination)
                    callback(null)
                },
            )
        }

        extractDestinationPath?.let { archivePath ->
            ExtractDestinationDialog(
                archiveName = archivePath.substringAfterLast('/'),
                rootPath = rootPath,
                listFolders = { path, callback -> viewModel.listFolders(path, callback) },
                onDismiss = { extractDestinationPath = null },
                onConfirm = { destination, callback ->
                    requestExtract(archivePath, destination)
                    callback(null)
                },
            )
        }

        pendingExtract?.let { pending ->
            ExtractConflictDialog(
                conflicts = pending.conflicts,
                onDismiss = { pendingExtract = null },
                onChoose = { policy ->
                    pendingExtract = null
                    viewModel.extractArchive(pending.archivePath, pending.destDir, policy)
                },
            )
        }

        archiveBrowseTarget?.let { target ->
            ArchiveBrowserDialog(
                archiveName = target.name,
                entries = archiveEntries,
                loading = archiveLoading,
                error = archiveError,
                onRetry = { openArchiveBrowser(target) },
                onDismiss = {
                    archiveBrowseTarget = null
                    archiveEntries = emptyList()
                    archiveError = null
                },
            )
        }

        state.operation?.let { operation ->
            OperationProgressDialog(
                operation = operation,
                rootPath = rootPath,
                onCancel = viewModel::cancelOperation,
            )
        }

        state.failureReport?.let { report ->
            AlertDialog(
                onDismissRequest = viewModel::dismissFailureReport,
                containerColor = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                title = { Text("Some items failed", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        text = report,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = viewModel::dismissFailureReport) { Text("Close") }
                },
            )
        }
    }
}

@Composable
private fun SelectionHeader(
    allSelected: Boolean,
    selectedCount: Int,
    onToggleAll: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onToggleAll,
                colors = ButtonDefaults.textButtonColors(contentColor = Accent),
            ) {
                Text(if (allSelected) "Deselect all" else "Select all")
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = "$selectedCount selected",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onCancel) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancel selection",
                    tint = TextPrimary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RootLargeHeader(
    state: ExplorerUiState,
    scrollBehavior: TopAppBarScrollBehavior,
    onSortSelected: (SortKey) -> Unit,
    onShowHiddenToggle: (Boolean) -> Unit,
) {
    LargeTopAppBar(
        title = {
            val titleStyle = LocalTextStyle.current
            val appFont = MaterialTheme.typography.titleLarge.fontFamily
            // LargeTopAppBar renders the title twice (expanded and compact);
            // the compact title style has a smaller font size.
            val isLargeTitle = titleStyle.fontSize.value >= 25f

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Internal Storage",
                    style = titleStyle.copy(
                        fontFamily = appFont,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isLargeTitle) {
                    val stats = state.storageStats
                    if (stats != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${formatGigabytes(stats.usedBytes)} used · " +
                                "${formatGigabytes(stats.freeBytes)} free",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = appFont),
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { stats.usedFraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = Accent,
                            trackColor = SurfaceRaised,
                        )
                    }
                }
            }
        },
        actions = {
            SortMenuButton(
                state = state,
                onSortSelected = onSortSelected,
                onShowHiddenToggle = onShowHiddenToggle,
            )
        },
        expandedHeight = 160.dp,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background,
            titleContentColor = TextPrimary,
            actionIconContentColor = TextPrimary,
        ),
        scrollBehavior = scrollBehavior,
    )
}

@Composable
private fun ExplorerHeader(
    state: ExplorerUiState,
    rootPath: String,
    onNavigateUp: () -> Unit,
    onSortSelected: (SortKey) -> Unit,
    onShowHiddenToggle: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.currentPath != rootPath) {
                IconButton(onClick = onNavigateUp) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Parent folder")
                }
            } else {
                Spacer(Modifier.width(12.dp))
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = folderName(state.currentPath, rootPath),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (state.currentPath == rootPath) {
                        "Shared internal storage"
                    } else {
                        displayPath(state.currentPath, rootPath)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            SortMenuButton(
                state = state,
                onSortSelected = onSortSelected,
                onShowHiddenToggle = onShowHiddenToggle,
            )
        }
    }
}

@Composable
private fun SortMenuButton(
    state: ExplorerUiState,
    onSortSelected: (SortKey) -> Unit,
    onShowHiddenToggle: (Boolean) -> Unit,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    Box {
        TextButton(
            onClick = { sortMenuExpanded = true },
            colors = ButtonDefaults.textButtonColors(contentColor = TextSecondary),
        ) {
            Text(
                text = sortShortLabel(state.sortKey),
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
            )
            Icon(
                imageVector = Icons.Default.ArrowDropDown,
                contentDescription = "Sort",
                tint = TextSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = sortMenuExpanded,
            onDismissRequest = { sortMenuExpanded = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(12.dp),
        ) {
            SortKey.values().forEach { key ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = sortLabel(key),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    onClick = {
                        sortMenuExpanded = false
                        onSortSelected(key)
                    },
                    trailingIcon = if (key == state.sortKey) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
            HorizontalDivider(color = Hairline)
            DropdownMenuItem(
                text = {
                    Text(
                        text = "Show hidden files",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                onClick = {
                    sortMenuExpanded = false
                    onShowHiddenToggle(!state.showHidden)
                },
                leadingIcon = {
                    Checkbox(
                        checked = state.showHidden,
                        onCheckedChange = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(
    entry: FileEntry,
    thumbnailLoader: ThumbnailLoader,
    highlighted: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onSwipeLeft: () -> Unit,
) {
    var targetOffset by remember { mutableFloatStateOf(0f) }
    var gestureState by remember { mutableStateOf(RowGestureState.Idle) }
    val dragging = gestureState == RowGestureState.HorizontalDrag
    val currentOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val swipeOffset by animateFloatAsState(
        targetValue = targetOffset,
        animationSpec = if (dragging) snap() else spring(dampingRatio = 0.85f, stiffness = 700f),
        label = "rowSwipeOffset",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds(),
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = "Actions",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = swipeOffset }
                .background(
                    when {
                        selected -> AccentContainer
                        highlighted -> MaterialTheme.colorScheme.surfaceVariant
                        else -> MaterialTheme.colorScheme.background
                    },
                )
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        if (gestureState != RowGestureState.HorizontalDrag) {
                            gestureState = RowGestureState.LongPress
                            onLongPress()
                        }
                    },
                )
                .pointerInput(entry.path) {
                    // Swipe can start from most of the row (10%..100%), leaving
                    // the left edge free for the system back gesture.
                    val zoneStart = 0.10f
                    val maxReveal = 96.dp.toPx()
                    val triggerDistance = 72.dp.toPx()

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        gestureState = RowGestureState.Idle
                        targetOffset = 0f
                        if (down.position.x < size.width * zoneStart) {
                            return@awaitEachGesture
                        }

                        var totalHorizontal = 0f
                        var rejected = false
                        val drag = awaitTouchSlopOrCancellation(down.id) { change, _ ->
                            if (rejected) return@awaitTouchSlopOrCancellation

                            val total = change.position - down.position
                            val horizontalDominant = abs(total.x) > abs(total.y)
                            val leftward = total.x < 0f
                            val longPressActive =
                                gestureState == RowGestureState.LongPress

                            if (!horizontalDominant) {
                                // Vertical scroll wins; never consume its events.
                                gestureState = RowGestureState.VerticalScroll
                                rejected = true
                                return@awaitTouchSlopOrCancellation
                            }
                            if (!leftward || longPressActive) {
                                // Rightward swipes and post-long-press drags do nothing.
                                gestureState = RowGestureState.Ignored
                                rejected = true
                                return@awaitTouchSlopOrCancellation
                            }

                            // Horizontal left is dominant: claim the gesture from
                            // LazyColumn and clickable long-press handling.
                            totalHorizontal = total.x
                            targetOffset = total.x.coerceIn(-maxReveal, 0f)
                            gestureState = RowGestureState.HorizontalDrag
                            change.consume()
                        } ?: run {
                            gestureState = RowGestureState.Idle
                            targetOffset = 0f
                            return@awaitEachGesture
                        }

                        val completed = horizontalDrag(drag.id) { change ->
                            val dx = change.positionChange().x
                            totalHorizontal += dx
                            if (dx < 0f || targetOffset < 0f) {
                                targetOffset = (targetOffset + dx)
                                    .coerceIn(-maxReveal, 0f)
                            }
                            change.consume()
                        }

                        val accepted = completed &&
                            totalHorizontal <= -triggerDistance &&
                            gestureState == RowGestureState.HorizontalDrag
                        gestureState = RowGestureState.Idle
                        targetOffset = 0f
                        if (accepted) {
                            currentOnSwipeLeft()
                        }
                    }
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileThumbnail(
                entry = entry,
                loader = thumbnailLoader,
                tint = if (entry.isDir) TextPrimary else TextSecondary,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                FileNameText(
                    name = entry.name,
                    category = entry.category,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = secondaryInfo(entry),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Spacer(Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = Accent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Empty folder",
                style = MaterialTheme.typography.titleMedium,
                color = TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Use the + button to create a file or folder",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
    }
}

@Composable
private fun ErrorState(message: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}
