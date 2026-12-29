package com.offline.filemanager.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.offline.filemanager.ui.components.FileNameText
import com.offline.filemanager.ui.components.FileTypeIcon
import com.offline.filemanager.ui.components.displayPath
import com.offline.filemanager.ui.components.splitFileName
import com.offline.filemanager.ui.theme.Accent
import com.offline.filemanager.ui.theme.Hairline
import com.offline.filemanager.ui.theme.TextPrimary
import com.offline.filemanager.ui.theme.TextSecondary
import uniffi.rust_core.SearchHit
import java.text.NumberFormat

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    rootPath: String,
    onBack: () -> Unit,
    onResultSelected: (SearchHit) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()

    // Always start a new query from the top of the result list. Without this,
    // LazyListState keeps the old scroll offset when results are replaced and
    // a new search can open scrolled near the bottom.
    LaunchedEffect(state.query) {
        listState.scrollToItem(0)
    }

    DisposableEffect(Unit) {
        viewModel.onScreenOpened()
        onDispose { viewModel.onScreenClosed() }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Default.ArrowBack, contentDescription = "Back")
            }
            BasicTextField(
                value = state.query,
                onValueChange = viewModel::onQueryChanged,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = TextPrimary),
                cursorBrush = SolidColor(TextPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                decorationBox = { innerTextField ->
                    Box(Modifier.fillMaxWidth()) {
                        if (state.query.isEmpty()) {
                            Text(
                                text = "Search files and folders",
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextSecondary,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (state.query.isNotEmpty()) {
                IconButton(onClick = { viewModel.onQueryChanged("") }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search")
                }
            }
        }

        HorizontalDivider(color = Hairline)
        SearchStatus(state)

        Box(Modifier.fillMaxSize()) {
            when {
                state.query.isBlank() -> {
                    SearchHint(state)
                }

                state.error != null && state.results.isEmpty() -> {
                    SearchError(
                        message = state.error ?: "",
                        onRetry = { viewModel.onQueryChanged(state.query) },
                    )
                }

                state.results.isEmpty() && !state.isSearching -> {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (state.discovering) {
                                "No matches yet — still scanning Internal storage"
                            } else {
                                "No matches for “${state.query}”"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(state.results, key = { it.path }) { hit ->
                            SearchResultRow(
                                hit = hit,
                                rootPath = rootPath,
                                onClick = { onResultSelected(hit) },
                            )
                        }
                    }
                }
            }

            if (state.isSearching) {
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
}

@Composable
private fun SearchStatus(state: SearchUiState) {
    val count = remember(state.discoveredCount) {
        NumberFormat.getIntegerInstance().format(state.discoveredCount)
    }
    val text = when {
        state.discovering -> "Scanning Internal storage… $count items"
        state.truncated -> "Indexed first $count items"
        state.indexComplete && state.discoveredCount > 0 -> "$count items indexed"
        else -> ""
    }
    if (text.isNotEmpty()) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    } else {
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun SearchHint(state: SearchUiState) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Fuzzy filename search",
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Type part of a filename to search all accessible shared storage. Results are ranked by match quality.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
            if (state.discovering) {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Preparing the search collection in the background…",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun SearchError(message: String, onRetry: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

@Composable
private fun SearchResultRow(
    hit: SearchHit,
    rootPath: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileTypeIcon(
            category = hit.category,
            modifier = Modifier.size(26.dp),
            tint = if (hit.isDir) TextPrimary else TextSecondary,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            val parts = remember(hit.name, hit.category) {
                splitFileName(hit.name, hit.category)
            }
            val stem = remember(parts, hit.matchIndices) {
                highlightedName(parts.stem, hit.matchIndices)
            }
            val extension = remember(parts, hit.matchIndices) {
                parts.extension?.let {
                    highlightedName(
                        name = it,
                        matchIndices = hit.matchIndices,
                        baseByteOffset = parts.stemUtf8Length,
                    )
                }
            }
            FileNameText(
                stem = stem,
                extension = extension,
                style = MaterialTheme.typography.bodyLarge,
                color = TextPrimary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = displayPath(hit.parent, rootPath),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Rust returns UTF-8 byte offsets for matched characters. Compose needs
 * UTF-16 string indices, so walk code points and track byte lengths.
 */
private fun highlightedName(
    name: String,
    matchIndices: List<UInt>,
    baseByteOffset: Int = 0,
): AnnotatedString {
    if (matchIndices.isEmpty()) return AnnotatedString(name)
    val matchedBytes = matchIndices.mapTo(HashSet()) { it.toInt() - baseByteOffset }
    val builder = AnnotatedString.Builder()
    var charIndex = 0
    var byteOffset = 0
    while (charIndex < name.length) {
        val codePoint = name.codePointAt(charIndex)
        val charCount = Character.charCount(codePoint)
        val segment = name.substring(charIndex, charIndex + charCount)
        val byteLength = when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }
        if (byteOffset in matchedBytes) {
            builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = TextPrimary)) {
                append(segment)
            }
        } else {
            builder.append(segment)
        }
        byteOffset += byteLength
        charIndex += charCount
    }
    return builder.toAnnotatedString()
}
