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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.offline.filemanager.platform.FileOpener
import com.offline.filemanager.ui.components.FileTypeIcon
import com.offline.filemanager.ui.components.displayPath
import com.offline.filemanager.ui.components.folderName
import com.offline.filemanager.ui.components.formatGigabytes
import com.offline.filemanager.ui.components.secondaryInfo
import com.offline.filemanager.ui.components.sortLabel
import com.offline.filemanager.ui.components.sortShortLabel
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.SurfaceRaised
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import kotlinx.coroutines.launch
import uniffi.rust_core.FileEntry
import uniffi.rust_core.SortKey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(
    viewModel: ExplorerViewModel,
    onOpenSearch: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val rootPath = viewModel.rootPath
    val context = LocalContext.current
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
    var transferRequest by remember { mutableStateOf<TransferRequest?>(null) }

    LaunchedEffect(Unit) { viewModel.start() }

    LaunchedEffect(state.currentPath) {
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

    fun showMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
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
        enabled = expanded || sheetEntry != null || createSheetVisible || createKind != null ||
            renameTarget != null || deleteTarget != null || propertiesTarget != null ||
            transferRequest != null || state.currentPath != rootPath,
    ) {
        when {
            sheetEntry != null -> sheetEntry = null
            createKind != null -> createKind = null
            createSheetVisible -> createSheetVisible = false
            renameTarget != null -> renameTarget = null
            deleteTarget != null -> deleteTarget = null
            propertiesTarget != null -> propertiesTarget = null
            transferRequest != null -> transferRequest = null
            expanded -> expanded = false
            state.currentPath != rootPath -> viewModel.navigateUp()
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
                if (state.currentPath == rootPath) {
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
                                EntryRow(
                                    entry = entry,
                                    highlighted = entry.path == state.highlightedPath,
                                    onClick = { openEntry(entry) },
                                    onOpenActions = { sheetEntry = entry },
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

                        ActionCapability.PROPERTIES -> {
                            sheetEntry = null
                            propertiesTarget = entry
                        }

                        ActionCapability.DELETE -> {
                            sheetEntry = null
                            deleteTarget = entry
                        }

                        // Future archive capabilities are not exposed yet.
                        ActionCapability.BROWSE_ARCHIVE,
                        ActionCapability.EXTRACT -> Unit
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
    highlighted: Boolean,
    onClick: () -> Unit,
    onOpenActions: () -> Unit,
) {
    var targetOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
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
                    if (highlighted) MaterialTheme.colorScheme.surfaceVariant
                    else MaterialTheme.colorScheme.background,
                )
                .combinedClickable(onClick = onClick, onLongClick = onOpenActions)
                .pointerInput(entry.path) {
                    // Swipe starts in the right half of the row (50%..100%).
                    // Vertical scrolling is untouched because the detector
                    // only claims gestures after horizontal touch slop.
                    val zoneStart = 0.50f
                    val maxReveal = 96.dp.toPx()
                    val triggerDistance = 48.dp.toPx()
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            dragging = start.x >= size.width * zoneStart
                        },
                        onDragEnd = {
                            if (dragging && -targetOffset >= triggerDistance) {
                                onOpenActions()
                            }
                            dragging = false
                            targetOffset = 0f
                        },
                        onDragCancel = {
                            dragging = false
                            targetOffset = 0f
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (!dragging) return@detectHorizontalDragGestures
                            if (dragAmount < 0f || targetOffset < 0f) {
                                targetOffset = (targetOffset + dragAmount)
                                    .coerceIn(-maxReveal, 0f)
                                change.consume()
                            }
                        },
                    )
                }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileTypeIcon(
                category = entry.category,
                modifier = Modifier.size(28.dp),
                tint = if (entry.isDir) TextPrimary else TextSecondary,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
