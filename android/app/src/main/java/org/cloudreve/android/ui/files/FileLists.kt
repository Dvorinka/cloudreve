package org.cloudreve.android.ui.files

import org.cloudreve.android.data.ViewMode
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextAlign
import org.cloudreve.android.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.ui.files.transfers.UploadsCard
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.LazyGridState

// ---- content --------------------------------------------------------------

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun FileList(
    state: FilesUiState,
    viewModel: FilesViewModel,
    listState: LazyListState,
    actionsFor: (FileObject) -> FileActions,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 5.dp, bottom = 16.dp),
    ) {
        uploadItems(state, viewModel)
        if (state.virtual && !state.inTrash) {
            // Timeline views read by day, like the Files app's category lists.
            state.files.groupBy { dayKey(it.updatedAt) }.forEach { (day, group) ->
                stickyHeader(key = "day-$day") {
                    DayHeader(
                        label = dayGroupLabel(group.first().updatedAt),
                        allSelected = group.all { it.path in state.selected },
                        onToggle = { viewModel.toggleGroup(group) },
                    )
                }
                items(group, key = { it.id + it.path }) { file ->
                    FileListItem(
                        file = file,
                        thumbUrl = rememberThumbUrl(viewModel, file),
                        selecting = state.selecting,
                        selected = file.path in state.selected,
                        downloadProgress = state.downloadProgressFor(file.path),
                        downloading = state.isDownloading(file.path),
                        downloadBadge = state.downloadBadgeFor(file),
                        actions = actionsFor(file),
                        subtitle = "${subtitleFor(file.size, file.updatedAt, file.isFolder)} - ${CrUri.parentDisplayName(file.path)}",
                    )
                }
            }
            if (state.loadingMore) item { LoadingMoreRow() }
            return@LazyColumn
        }
        items(state.files, key = { it.id + it.path }) { file ->
            FileListItem(
                file = file,
                thumbUrl = rememberThumbUrl(viewModel, file),
                selecting = state.selecting,
                selected = file.path in state.selected,
                downloadProgress = state.downloadProgressFor(file.path),
                downloading = state.isDownloading(file.path),
                downloadBadge = state.downloadBadgeFor(file),
                actions = actionsFor(file),
                subtitle = if (state.inTrash) {
                    "Deleted ${formatDate(file.updatedAt)} - from ${file.restoreUri?.let { CrUri.displayName(it) } ?: "unknown"}"
                } else {
                    subtitleFor(file.size, file.updatedAt, file.isFolder)
                },
            )
        }
        if (state.loadingMore) {
            item { LoadingMoreRow() }
        }
    }
}

@Composable
internal fun FileGrid(
    state: FilesUiState,
    viewModel: FilesViewModel,
    gridState: LazyGridState,
    actionsFor: (FileObject) -> FileActions,
) {
    val gallery = state.category?.gallery == true || state.effectiveMode == ViewMode.GALLERY
    val sectioned = !state.virtual
    val (folders, files) = remember(state.files, sectioned) {
        if (sectioned) state.files.partition { it.isFolder } else emptyList<FileObject>() to state.files
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = if (gallery) 118.dp else 152.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = if (gallery) PaddingValues(start = 3.dp, end = 3.dp, top = 3.dp, bottom = 16.dp)
        else PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(if (gallery) 3.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (gallery) 3.dp else 8.dp),
    ) {
        if (state.uploadsHere.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "uploads") { UploadsCard(state.uploadsHere, viewModel::cancelUpload) }
        }
        if (folders.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "folders-heading") { GridSectionHeading("Folders") }
            items(folders, key = { it.id + it.path }) { folder ->
                FileListItem(
                    file = folder,
                    thumbUrl = null,
                    selecting = state.selecting,
                    selected = folder.path in state.selected,
                    actions = actionsFor(folder),
                    subtitle = "",
                    compact = true,
                )
            }
        }
        if (sectioned && files.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "files-heading") { GridSectionHeading("Files") }
        }
        items(files, key = { it.id + it.path }) { file ->
            FileGridItem(
                file = file,
                thumbUrl = rememberThumbUrl(viewModel, file),
                selecting = state.selecting,
                selected = file.path in state.selected,
                downloadProgress = state.downloadProgressFor(file.path),
                downloading = state.isDownloading(file.path),
                downloadBadge = state.downloadBadgeFor(file),
                actions = actionsFor(file),
                gallery = gallery,
            )
        }
        if (state.loadingMore) {
            item(span = { GridItemSpan(maxLineSpan) }) { LoadingMoreRow() }
        }
    }
}

@Composable
private fun GridSectionHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp).semantics { heading() },
    )
}

private fun LazyListScope.uploadItems(state: FilesUiState, viewModel: FilesViewModel) {
    if (state.uploadsHere.isNotEmpty()) {
        item(key = "uploads") { UploadsCard(state.uploadsHere, viewModel::cancelUpload) }
    }
}

/** Day separator with a Files-app style select-all circle at the end. */
@Composable
private fun DayHeader(label: String, allSelected: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onToggle, modifier = Modifier.size(36.dp)) {
            Icon(
                if (allSelected) Icons.Default.CheckCircle else Icons.Outlined.CheckCircle,
                contentDescription = if (allSelected) "Clear selection for $label" else "Select all from $label",
                tint = if (allSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun LoadingMoreRow() {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(12.dp),
        horizontalArrangement = Arrangement.Center,
    ) { CircularProgressIndicator(Modifier.size(28.dp)) }
}

@Composable
internal fun EmptyState(
    icon: ImageVector = ImageVector.vectorResource(R.drawable.file_empty),
    title: String,
    detail: String? = null,
    action: Pair<String, () -> Unit>? = null,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(72.dp),
            )
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp),
            )
            if (detail != null) {
                Text(
                    detail,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (action != null) {
                FilledTonalButton(onClick = action.second, modifier = Modifier.padding(top = 12.dp)) { Text(action.first) }
            }
        }
    }
}
