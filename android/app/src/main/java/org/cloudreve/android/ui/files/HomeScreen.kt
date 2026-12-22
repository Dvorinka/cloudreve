package org.cloudreve.android.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.transfers.PhotoBackupCard
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync

/**
 * Landing page modelled on the system Files app: a search field, a Recent
 * strip of the newest files anywhere in the drive, category tiles, then
 * the storage entry (My files) and collections (offline files).
 */
@Composable
fun HomeScreen(
    state: FilesUiState,
    viewModel: FilesViewModel,
    onSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSyncActivity: () -> Unit,
    onOpenFile: (FileObject) -> Unit,
    onOpenMyFiles: () -> Unit,
    onOpenRecent: () -> Unit,
    onOpenCategory: (Category) -> Unit,
    onOpenOffline: () -> Unit,
    onOpenTrash: () -> Unit,
    onFileMore: (FileObject) -> Unit,
    onBackUpNow: () -> Unit,
    onRetryFailedBackups: () -> Unit,
    onOpenFolder: (String) -> Unit,
) {
    val activeTransfers = state.uploads.size + state.downloading.size + state.backgroundSyncs.size
    val issueCount = state.backupIssues.size
    val offlineBytes = state.favorites.sumOf { it.size }

    // Home has no top app bar, so the Scaffold gives it no top inset: take the
    // status bar height here or the search field draws under the clock.
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = 96.dp),
    ) {
        SearchField(
            onSearch = onSearch,
            onOpenSyncActivity = onOpenSyncActivity,
            onOpenSettings = onOpenSettings,
            syncBadgeColor = when {
                issueCount > 0 -> MaterialTheme.colorScheme.error
                activeTransfers > 0 -> MaterialTheme.colorScheme.primary
                else -> null
            },
        )

        // Unified Sync & Activity entry point.
        SyncStatusBanner(
            activeTransfers = activeTransfers,
            issueCount = issueCount,
            offlineCount = state.favorites.size,
            onClick = onOpenSyncActivity,
        )

        // Background work the user did not start right now still deserves a line.
        if (state.uploads.isNotEmpty() || state.backgroundSyncs.isNotEmpty()) {
            ActivityCard(state, onOpenUploads = onOpenSyncActivity)
        }
        state.backupStats?.let { stats ->
            PhotoBackupCard(
                stats = stats,
                running = state.backupRunning,
                live = state.backgroundSyncs.firstOrNull { it.kind == BackgroundSync.Kind.CAMERA },
                onSyncNow = onBackUpNow,
                onRetryFailed = onRetryFailedBackups,
                onOpenFolder = { onOpenFolder(stats.remoteFolder) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        SectionHeader("Recent", action = if (state.recent.isNotEmpty()) "See all" to onOpenRecent else null)
        when {
            state.recent.isEmpty() && state.recentLoading -> Box(
                Modifier
                    .fillMaxWidth()
                    .height(150.dp),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator(Modifier.size(28.dp)) }
            state.recent.isEmpty() -> Text(
                "Files you upload or change show up here",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
            )
            else -> LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.recent, key = { it.id }) { file ->
                    RecentCard(file, rememberThumbUrl(viewModel, file), { onOpenFile(file) }, { onFileMore(file) })
                }
            }
        }

        SectionHeader("Categories")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryTile(Category.IMAGES, Icons.Default.Image, FileKind.IMAGE.tint, Modifier.weight(1f)) { onOpenCategory(Category.IMAGES) }
                CategoryTile(Category.VIDEOS, Icons.Default.Videocam, FileKind.VIDEO.tint, Modifier.weight(1f)) { onOpenCategory(Category.VIDEOS) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryTile(Category.AUDIO, Icons.Default.MusicNote, FileKind.AUDIO.tint, Modifier.weight(1f)) { onOpenCategory(Category.AUDIO) }
                CategoryTile(Category.DOCUMENTS, Icons.Default.Description, FileKind.DOCUMENT.tint, Modifier.weight(1f)) { onOpenCategory(Category.DOCUMENTS) }
            }
        }

        SectionHeader("Storage")
        StorageHeroCard(
            serverHost = state.serverHost,
            capacity = state.capacity,
            onClick = onOpenMyFiles,
        )

        SectionHeader("Collections")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CollectionTile(
                title = "Offline files",
                subtitle = if (state.favorites.isEmpty()) "Nothing saved yet"
                else "${state.favorites.size} - ${formatSize(offlineBytes)}",
                icon = Icons.Default.OfflinePin,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                onClick = onOpenOffline,
            )
            CollectionTile(
                title = "Trash",
                subtitle = "Kept for 7 days",
                icon = Icons.Default.Delete,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
                onClick = onOpenTrash,
            )
        }
    }
}

@Composable
private fun SyncStatusBanner(
    activeTransfers: Int,
    issueCount: Int,
    offlineCount: Int,
    onClick: () -> Unit,
) {
    val accent = when {
        issueCount > 0 -> MaterialTheme.colorScheme.error
        activeTransfers > 0 -> MaterialTheme.colorScheme.primary
        else -> Color(0xFF2E7D32)
    }
    val icon = when {
        issueCount > 0 -> Icons.Default.WarningAmber
        activeTransfers > 0 -> Icons.Default.Sync
        else -> Icons.Default.CheckCircle
    }
    val title = when {
        activeTransfers > 0 -> "Syncing $activeTransfers active transfer${if (activeTransfers == 1) "" else "s"}"
        issueCount > 0 -> if (issueCount == 1) "1 backup issue needs attention" else "$issueCount backup issues need attention"
        else -> "Sync & Activity"
    }
    val subtitle = when {
        issueCount > 0 -> "Tap to inspect errors and retry"
        activeTransfers > 0 -> "Tap to view live progress"
        offlineCount > 0 -> "$offlineCount offline - all caught up"
        else -> "All caught up - tap for status"
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StorageHeroCard(
    serverHost: String,
    capacity: org.cloudreve.android.api.CapacityResponse?,
    onClick: () -> Unit,
) {
    val pct = if (capacity != null && capacity.total > 0) {
        (capacity.used.toDouble() / capacity.total).toFloat().coerceIn(0f, 1f)
    } else null
    val barColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 0.92f -> MaterialTheme.colorScheme.error
        pct >= 0.80f -> Color(0xFFB26A00)
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(FileKind.FOLDER.tint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Folder, contentDescription = null, tint = FileKind.FOLDER.tint, modifier = Modifier.size(24.dp))
                }
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("My files", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (serverHost.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            ) {
                                Text(
                                    serverHost,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        if (capacity != null && capacity.total > 0) {
                            "${formatSize(capacity.used)} of ${formatSize(capacity.total)} used"
                        } else {
                            "Browse all folders"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (pct != null) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinearProgressIndicator(
                        progress = { pct },
                        color = barColor,
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                    Text(
                        "${(pct * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = barColor,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivityCard(state: FilesUiState, onOpenUploads: () -> Unit) {
    Surface(
        onClick = onOpenUploads,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.uploads.forEach { u ->
                ActivityRow(
                    title = if (u.total > 1) "Uploading ${u.index + 1} of ${u.total}" else "Uploading",
                    detail = u.name.ifEmpty { "Waiting…" } + " • to " + CrUri.displayName(u.parentUri),
                    fraction = u.fraction,
                )
            }
            state.backgroundSyncs.forEach { b ->
                ActivityRow(
                    title = "${b.kind.label} • ${b.index + 1} of ${b.total}",
                    detail = b.name,
                    fraction = b.fraction,
                )
            }
        }
    }
}

@Composable
private fun ActivityRow(title: String, detail: String, fraction: Float?) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (fraction != null) {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun SearchField(
    onSearch: () -> Unit,
    onOpenSyncActivity: () -> Unit,
    onOpenSettings: () -> Unit,
    syncBadgeColor: Color?,
) {
    Surface(
        onClick = onSearch,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .height(56.dp),
    ) {
        Row(Modifier.fillMaxSize().padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Text(
                "Search Cloudreve",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            )
            Box {
                IconButton(onClick = onOpenSyncActivity) {
                    Icon(
                        Icons.Default.Sync,
                        contentDescription = "Sync & Activity",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (syncBadgeColor != null) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 10.dp, end = 10.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(syncBadgeColor),
                    )
                }
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, action: Pair<String, () -> Unit>? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (action != null) {
            TextButton(onClick = action.second) { Text(action.first) }
        }
    }
}

@Composable
private fun RecentCard(file: FileObject, thumbUrl: String?, onClick: () -> Unit, onMore: () -> Unit) {
    Column(Modifier.width(132.dp)) {
        Box(
            Modifier
                .size(132.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick),
        ) {
            FileThumb(file, thumbUrl, size = null, modifier = Modifier.fillMaxSize(), corner = 16.dp, iconSize = 44.dp)
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)),
            ) {
                IconButton(onClick = onMore, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More", modifier = Modifier.size(18.dp))
                }
            }
        }
        Text(
            file.name,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
        )
        Text(
            CrUri.parentDisplayName(file.path),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp),
        )
    }
}

@Composable
private fun CollectionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.height(84.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CategoryTile(
    category: Category,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.height(80.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(category.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        }
    }
}
