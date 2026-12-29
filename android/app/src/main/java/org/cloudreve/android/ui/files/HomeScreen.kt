package org.cloudreve.android.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.WarningAmber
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
import org.cloudreve.android.api.CapacityResponse
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.network.RouteState
import org.cloudreve.android.ui.files.transfers.PhotoBackupCard
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.ui.theme.CloudrevePalette
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync
import org.cloudreve.android.work.TransferNotifications

@Composable
fun HomeScreen(
    state: FilesUiState,
    viewModel: FilesViewModel,
    onSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDrivePicker: () -> Unit,
    onOpenSyncActivity: () -> Unit,
    onOpenFile: (FileObject) -> Unit,
    onOpenMyFiles: () -> Unit,
    onOpenDriveFiles: (String) -> Unit,
    onOpenRecent: () -> Unit,
    onOpenCategory: (Category) -> Unit,
    onOpenOffline: () -> Unit,
    onOpenTrash: () -> Unit,
    onFileMore: (FileObject) -> Unit,
    onBackUpNow: () -> Unit,
    onRetryFailedBackups: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onAddDrive: () -> Unit,
) {
    val activeTransfers = state.activeTransferCount
    val issueCount = state.backupIssues.size
    val savedBytes = (state.allFavorites.map { it.canonicalKey to it.size } +
        state.allDownloads.map { it.canonicalKey to it.size })
        .distinctBy { it.first }
        .sumOf { it.second }
    val activeAccount = state.activeAccount
    val activeAccent = activeAccount?.let { Color(it.accentColor) } ?: MaterialTheme.colorScheme.primary

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottom = 24.dp),
    ) {
        HomeHeader(
            activeAccount = activeAccount,
            activeRoute = state.activeRoute,
            driveCount = state.accounts.size,
            showAllDrives = state.showAllDrives,
            onOpenDrivePicker = onOpenDrivePicker,
            onOpenSettings = onOpenSettings,
        )

        SearchBarPill(onClick = onSearch)

        if (state.accounts.size > 1) {
            DriveChipsRow(
                accounts = state.accounts,
                routes = state.routes,
                activeAccountId = state.activeAccountId,
                showAllDrives = state.showAllDrives,
                onSelectAll = { viewModel.setShowAllDrives(true) },
                onSelectDrive = { id -> viewModel.switchAccount(id, openFiles = false) },
                onAddDrive = onAddDrive,
            )
        }

        if (activeTransfers > 0) {
            LiveActivityCard(
                state = state,
                onOpenActivity = onOpenSyncActivity,
            )
        } else {
            SyncStatusBanner(
                activeTransfers = activeTransfers,
                issueCount = issueCount,
                savedCount = state.savedItemCount,
                onClick = onOpenSyncActivity,
            )
        }

        state.backupStats?.let { stats ->
            PhotoBackupCard(
                stats = stats,
                running = state.backupRunning,
                live = state.backgroundSyncs.firstOrNull { it.kind == BackgroundSync.Kind.CAMERA },
                onSyncNow = onBackUpNow,
                onRetryFailed = onRetryFailedBackups,
                onOpenFolder = { onOpenFolder(stats.remoteFolder) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        SectionHeader(
            title = if (state.showAllDrives && state.accounts.size > 1) "Connected drives" else "Storage",
            action = if (state.accounts.size > 1) {
                (if (state.showAllDrives) "Active only" else "All drives") to {
                    viewModel.setShowAllDrives(!state.showAllDrives)
                }
            } else null,
        )
        if (state.showAllDrives && state.accounts.size > 1) {
            Column(
                Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                state.accounts.forEach { acc ->
                    DriveHeroCard(
                        account = acc,
                        route = state.routes[acc.id],
                        capacity = state.capacitiesByAccount[acc.id],
                        isActive = acc.id == state.activeAccountId,
                        onClick = { onOpenDriveFiles(acc.id) },
                    )
                }
            }
        } else {
            DriveHeroCard(
                account = activeAccount,
                route = state.activeRoute,
                capacity = state.capacity,
                isActive = true,
                fallbackHost = state.serverHost,
                modifier = Modifier.padding(horizontal = 16.dp),
                onClick = onOpenMyFiles,
            )
        }

        SectionHeader("Recent", action = if (state.recent.isNotEmpty()) "See all" to onOpenRecent else null)
        when {
            state.recent.isEmpty() && state.recentLoading -> CloudreveCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(104.dp),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                }
            }
            state.recent.isEmpty() -> CloudreveCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                onClick = onOpenMyFiles,
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(activeAccent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Cloud, contentDescription = null, tint = activeAccent, modifier = Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("No recent files yet", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Upload or open files in My files to see them here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            else -> LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.recent, key = { it.id }) { file ->
                    RecentCard(
                        file = file,
                        thumbUrl = rememberThumbUrl(viewModel, file),
                        badge = state.downloadBadgeFor(file),
                        sourceAccent = if (state.accounts.size > 1) activeAccent else null,
                        onClick = { onOpenFile(file) },
                        onMore = { onFileMore(file) },
                    )
                }
            }
        }

        SectionHeader("Categories")
        Column(
            Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryTile(Category.IMAGES, Icons.Rounded.Image, FileKind.IMAGE.tint, Modifier.weight(1f)) { onOpenCategory(Category.IMAGES) }
                CategoryTile(Category.VIDEOS, Icons.Rounded.Videocam, FileKind.VIDEO.tint, Modifier.weight(1f)) { onOpenCategory(Category.VIDEOS) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryTile(Category.AUDIO, Icons.Rounded.MusicNote, FileKind.AUDIO.tint, Modifier.weight(1f)) { onOpenCategory(Category.AUDIO) }
                CategoryTile(Category.DOCUMENTS, Icons.Rounded.Description, FileKind.DOCUMENT.tint, Modifier.weight(1f)) { onOpenCategory(Category.DOCUMENTS) }
            }
        }

        SectionHeader("Collections")
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CollectionTile(
                title = "Downloads",
                subtitle = if (state.savedItemCount == 0) "Nothing saved yet"
                else "${state.savedItemCount} - ${formatSize(savedBytes)}",
                icon = Icons.Rounded.DownloadDone,
                tint = CloudrevePalette.success(),
                modifier = Modifier.weight(1f),
                onClick = onOpenOffline,
            )
            CollectionTile(
                title = "Trash",
                subtitle = "Kept for 7 days",
                icon = Icons.Rounded.Delete,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
                onClick = onOpenTrash,
            )
        }
    }
}

@Composable
private fun HomeHeader(
    activeAccount: DriveAccount?,
    activeRoute: RouteState?,
    driveCount: Int,
    showAllDrives: Boolean,
    onOpenDrivePicker: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val accent = activeAccount?.let { Color(it.accentColor) } ?: MaterialTheme.colorScheme.primary
    val titleText = when {
        showAllDrives && driveCount > 1 -> "All drives ($driveCount)"
        activeAccount != null -> activeAccount.displayLabel
        else -> "Cloudreve"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onOpenDrivePicker,
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.weight(1f, fill = false),
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    titleText,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!showAllDrives && activeRoute != null) {
                    RouteBadge(route = activeRoute)
                }
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Switch drive",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onOpenSettings) {
            Icon(
                Icons.Rounded.Settings,
                contentDescription = "Settings",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun RouteBadge(route: RouteState, modifier: Modifier = Modifier) {
    val isLan = route.isLocalActive
    val tint = if (isLan) CloudrevePalette.lan() else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = if (isLan) 0.14f else 0.10f),
        border = BorderStroke(0.5.dp, tint.copy(alpha = if (isLan) 0.36f else 0.20f)),
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = if (isLan) Icons.Rounded.Lan else Icons.Rounded.Public,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(11.dp),
            )
            Text(
                route.routeSummary,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SearchBarPill(onClick: () -> Unit) {
    CloudreveCard(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .height(48.dp),
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                "Search files and folders",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DriveChipsRow(
    accounts: List<DriveAccount>,
    routes: Map<String, RouteState>,
    activeAccountId: String,
    showAllDrives: Boolean,
    onSelectAll: () -> Unit,
    onSelectDrive: (String) -> Unit,
    onAddDrive: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DriveChip(
            label = "All",
            accent = MaterialTheme.colorScheme.primary,
            selected = showAllDrives,
            routeTag = null,
            onClick = onSelectAll,
        )
        accounts.forEach { acc ->
            val route = routes[acc.id]
            DriveChip(
                label = acc.displayLabel,
                accent = Color(acc.accentColor),
                selected = !showAllDrives && acc.id == activeAccountId,
                routeTag = if (route?.isLocalActive == true) "LAN" else null,
                onClick = { onSelectDrive(acc.id) },
            )
        }
        Surface(
            onClick = onAddDrive,
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Add", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun DriveChip(
    label: String,
    accent: Color,
    selected: Boolean,
    routeTag: String?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (selected) accent.copy(alpha = 0.50f) else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) accent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            if (routeTag != null) {
                Text(
                    routeTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = CloudrevePalette.lan(),
                )
            }
        }
    }
}

@Composable
private fun SyncStatusBanner(
    activeTransfers: Int,
    issueCount: Int,
    savedCount: Int,
    onClick: () -> Unit,
) {
    val accent = when {
        issueCount > 0 -> MaterialTheme.colorScheme.error
        activeTransfers > 0 -> MaterialTheme.colorScheme.primary
        else -> CloudrevePalette.success()
    }
    val icon = when {
        issueCount > 0 -> Icons.Rounded.WarningAmber
        activeTransfers > 0 -> Icons.Rounded.Sync
        else -> Icons.Rounded.CheckCircle
    }
    val title = when {
        issueCount > 0 -> if (issueCount == 1) "1 backup issue needs attention" else "$issueCount backup issues need attention"
        else -> "Sync & Activity"
    }
    val subtitle = when {
        issueCount > 0 -> "Tap to inspect errors and retry"
        savedCount > 0 -> "$savedCount saved locally - all caught up"
        else -> "All caught up - tap for routes and sync"
    }

    CloudreveCard(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LiveActivityCard(state: FilesUiState, onOpenActivity: () -> Unit) {
    CloudreveCard(
        onClick = onOpenActivity,
        shape = RoundedCornerShape(14.dp),
        borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.activeDownloads.take(2).forEach { dl ->
                ActivityRow(
                    title = "Downloading ${dl.name.ifEmpty { "..." }}",
                    detail = TransferNotifications.formatTransferProgress(dl.done, dl.total, dl.speedBps.takeIf { it > 0L }),
                    fraction = dl.fraction,
                )
            }
            state.uploads.take(2).forEach { u ->
                ActivityRow(
                    title = if (u.total > 1) "Uploading ${u.index + 1} of ${u.total}" else "Uploading ${u.name.ifEmpty { "..." }}",
                    detail = "To ${CrUri.displayName(u.parentUri)}",
                    fraction = u.fraction,
                )
            }
            state.backgroundSyncs.take(1).forEach { b ->
                ActivityRow(
                    title = "${b.kind.label} (${b.index + 1}/${b.total})",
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
        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(999.dp)),
            )
        }
    }
}

@Composable
private fun DriveHeroCard(
    account: DriveAccount?,
    route: RouteState?,
    capacity: CapacityResponse?,
    isActive: Boolean,
    fallbackHost: String = "",
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val accent = account?.let { Color(it.accentColor) } ?: MaterialTheme.colorScheme.primary
    val host = route?.activeUrl?.let(::hostLabel)
        ?: account?.primaryUrl?.let(::hostLabel)
        ?: fallbackHost
    val title = account?.displayLabel ?: "My files"
    val pct = if (capacity != null && capacity.total > 0L) {
        (capacity.used.toDouble() / capacity.total.toDouble()).toFloat().coerceIn(0f, 1f)
    } else null
    val barColor = when {
        pct == null -> accent
        pct >= 0.92f -> MaterialTheme.colorScheme.error
        pct >= 0.80f -> CloudrevePalette.warning()
        else -> accent
    }

    CloudreveCard(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        borderColor = if (isActive) accent.copy(alpha = 0.38f) else MaterialTheme.colorScheme.outlineVariant,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(4.dp)
                    .height(if (pct != null) 96.dp else 72.dp)
                    .background(accent),
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp, vertical = 13.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(accent.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Folder, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (route != null) {
                                RouteBadge(route)
                            }
                        }
                        Text(
                            if (capacity != null && capacity.total > 0L) {
                                "${formatSize(capacity.used)} / ${formatSize(capacity.total)} - $host"
                            } else {
                                if (host.isNotBlank()) "Browse folders on $host" else "Browse all folders"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (pct != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = { pct },
                            color = barColor,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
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
}

@Composable
private fun SectionHeader(title: String, action: Pair<String, () -> Unit>? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (action != null) {
            TextButton(onClick = action.second) { Text(action.first) }
        }
    }
}

@Composable
private fun RecentCard(
    file: FileObject,
    thumbUrl: String?,
    badge: org.cloudreve.android.data.DownloadBadgeState,
    sourceAccent: Color?,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    Column(Modifier.width(124.dp)) {
        Box(
            Modifier
                .size(124.dp)
                .clickable(onClick = onClick),
        ) {
            FileThumb(
                file = file,
                thumbUrl = thumbUrl,
                size = null,
                modifier = Modifier.fillMaxSize(),
                corner = 14.dp,
                iconSize = 40.dp,
                downloadBadge = badge,
                sourceAccent = sourceAccent,
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f)),
            ) {
                IconButton(onClick = onMore, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "More", modifier = Modifier.size(16.dp))
                }
            }
        }
        Text(
            file.name,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        Text(
            CrUri.parentDisplayName(file.path),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, end = 2.dp),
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
    CloudreveCard(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.height(74.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    CloudreveCard(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.height(66.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tint.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(category.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
