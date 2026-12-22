package org.cloudreve.android.ui.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.ui.files.transfers.PhotoBackupCard
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/**
 * Unified Sync & Activity Center bringing together active uploads/downloads,
 * photo backup progress with per-item retry on errors, SAF folder sync, and
 * Android OS integration status.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncActivityScreen(
    state: FilesUiState,
    onBack: () -> Unit,
    onSyncAll: () -> Unit,
    onCancelUpload: (UUID) -> Unit,
    onBackUpNow: () -> Unit,
    onRetryAllBackups: () -> Unit,
    onRetryBackupItem: (String) -> Unit,
    onSyncFolderNow: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenSettings: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
) {
    BackHandler(onBack = onBack)
    val activeTransfers = state.uploads.size + state.downloading.size + state.backgroundSyncs.size
    val issueCount = state.backupIssues.size

    Surface(Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Sync & Activity", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (state.serverHost.isNotBlank()) {
                                Text(
                                    state.serverHost,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        IconButton(onClick = onSyncAll) {
                            Icon(Icons.Default.Sync, contentDescription = "Sync now")
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    HeroStatusCard(
                        activeTransfers = activeTransfers,
                        issueCount = issueCount,
                        offlineCount = state.favorites.size,
                        onSyncAll = onSyncAll,
                    )
                }

                if (activeTransfers > 0) {
                    item {
                        SectionHeading("Active transfers")
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                state.uploads.forEach { upload ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.CloudUpload,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                            Text(
                                                upload.name.ifEmpty { "Waiting to upload..." },
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (upload.size > 0) "${formatSize(upload.sent)} of ${formatSize(upload.size)} - ${CrUri.displayName(upload.parentUri)}"
                                                else "To ${CrUri.displayName(upload.parentUri)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            if (upload.fraction != null) {
                                                LinearProgressIndicator(
                                                    progress = { upload.fraction!! },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            } else {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            }
                                        }
                                        IconButton(onClick = { onCancelUpload(upload.id) }) {
                                            Icon(Icons.Default.Close, contentDescription = "Cancel upload")
                                        }
                                    }
                                }
                                state.backgroundSyncs.forEach { sync ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Sync,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                            Text(
                                                "${sync.kind.label} (${sync.index + 1}/${sync.total})",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                sync.name,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            LinearProgressIndicator(
                                                progress = { sync.fraction },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                                state.downloading.entries.forEach { (path, fraction) ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Download,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                            Text(
                                                CrUri.fileName(path),
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            if (fraction != null) {
                                                LinearProgressIndicator(
                                                    progress = { fraction },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            } else {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    SectionHeading("Photo backup")
                    val stats = state.backupStats
                    if (stats != null) {
                        PhotoBackupCard(
                            stats = stats,
                            running = state.backupRunning,
                            live = state.backgroundSyncs.firstOrNull { it.kind == BackgroundSync.Kind.CAMERA },
                            onSyncNow = onBackUpNow,
                            onRetryFailed = onRetryAllBackups,
                            onOpenFolder = { onOpenFolder(stats.remoteFolder) },
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.Default.CloudUpload,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text("Photo backup is off", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Enable camera roll backup in Settings to keep photos synced.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(onClick = onOpenSettings) { Text("Set up") }
                            }
                        }
                    }
                }

                if (state.backupIssues.isNotEmpty()) {
                    item {
                        SectionHeading("Needs attention ($issueCount)")
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                state.backupIssues.forEachIndexed { idx, issue ->
                                    BackupIssueRow(issue, onRetry = { onRetryBackupItem(issue.sha256) })
                                    if (idx < state.backupIssues.lastIndex) {
                                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    SectionHeading("Folder sync")
                    val folder = state.syncFolder
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    tint = if (folder?.enabled == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (folder?.enabled == true && folder.treeUri != null) "Mirroring local folder" else "Folder sync is off",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        if (folder?.enabled == true) {
                                            val policy = if (folder.wifiOnly) "Wi-Fi only" else "Any network"
                                            val last = folder.lastSyncAt.takeIf { it > 0 }?.let { " - last ${formatShortTime(it)}" }.orEmpty()
                                            "${CrUri.displayPath(folder.remoteFolder)} - $policy$last"
                                        } else {
                                            "Mirror any device folder into Cloudreve automatically."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = onOpenSettings) {
                                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Configure")
                                }
                                if (folder?.enabled == true && folder.treeUri != null) {
                                    TextButton(onClick = onSyncFolderNow) {
                                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Sync now")
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    SectionHeading("Android integrations")
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            IntegrationRow(Icons.Default.FolderOpen, "Files app provider", "Browse Cloudreve from the system Files app")
                            IntegrationRow(Icons.Default.Share, "Share-target uploads", "Send files from any app straight to My files")
                            IntegrationRow(Icons.Default.Tune, "Quick Settings tile", "Toggle camera backup from the notification shade")
                            IntegrationRow(Icons.Default.CheckCircle, "Offline Sharesheet", "Share cached offline copies without a connection")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroStatusCard(
    activeTransfers: Int,
    issueCount: Int,
    offlineCount: Int,
    onSyncAll: () -> Unit,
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
        activeTransfers > 0 -> "$activeTransfers transfer${if (activeTransfers == 1) "" else "s"} in progress"
        issueCount > 0 -> if (issueCount == 1) "1 item needs attention" else "$issueCount items need attention"
        else -> "Everything is up to date"
    }
    val detail = when {
        issueCount > 0 -> "Review failed or missing backup items below to retry."
        activeTransfers > 0 -> "Uploads and background syncs stay active in WorkManager."
        else -> "No pending errors. Offline copies are ready whenever you disconnect."
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricPill("Active", activeTransfers.toString(), MaterialTheme.colorScheme.primary)
                    MetricPill("Issues", issueCount.toString(), if (issueCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    MetricPill("Offline", offlineCount.toString(), MaterialTheme.colorScheme.secondary)
                }
                FilledTonalButton(onClick = onSyncAll) {
                    Text("Sync all")
                }
            }
        }
    }
}

@Composable
private fun MetricPill(label: String, value: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tint.copy(alpha = 0.12f),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = tint)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BackupIssueRow(issue: BackupLedger.Item, onRetry: () -> Unit) {
    val isMissing = issue.state == BackupLedger.State.MISSING
    val tint = if (isMissing) Color(0xFFB26A00) else MaterialTheme.colorScheme.error
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (isMissing) Icons.Default.WarningAmber else Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    issue.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Surface(shape = RoundedCornerShape(6.dp), color = tint.copy(alpha = 0.14f)) {
                    Text(
                        if (isMissing) "Missing" else "Failed",
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                issue.error?.takeIf { it.isNotBlank() } ?: formatSize(issue.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onRetry) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Retry")
        }
    }
}

@Composable
private fun IntegrationRow(icon: ImageVector, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = "Enabled",
            tint = Color(0xFF2E7D32),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 6.dp),
    )
}

private fun formatShortTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))
