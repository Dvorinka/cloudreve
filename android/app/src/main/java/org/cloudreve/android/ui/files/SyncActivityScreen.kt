package org.cloudreve.android.ui.files

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.ui.files.transfers.PhotoBackupCard
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.ui.theme.CloudrevePalette
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync
import org.cloudreve.android.work.TransferNotifications
import java.text.DateFormat
import java.util.Date
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncActivityScreen(
    state: FilesUiState,
    showBack: Boolean = true,
    onOpenMenu: (() -> Unit)? = null,
    onBack: () -> Unit,
    onSyncAll: () -> Unit,
    onRecheckRoutes: () -> Unit = {},
    onRefreshTasks: () -> Unit = {},
    onAddRemoteDownload: (urls: List<String>, dst: String, fileName: String) -> Unit = { _, _, _ -> },
    onRetryTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    onDeleteTask: (String) -> Unit = {},
    onCancelUpload: (UUID) -> Unit,
    onCancelDownload: (UUID) -> Unit = {},
    onBackUpNow: () -> Unit,
    onRetryAllBackups: () -> Unit,
    onRetryBackupItem: (String) -> Unit,
    onSyncFolderNow: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenSettings: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
) {
    if (showBack) BackHandler(onBack = onBack)
    val context = LocalContext.current
    val notifAllowed = TransferNotifications.canPost(context)
    val activeTransfers = state.activeTransferCount
    val issueCount = state.backupIssues.size
    var remoteDialogOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { onRefreshTasks() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Scaffold(
            snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Sync & Activity", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val sub = state.activeRoute?.let { "${hostLabel(it.activeUrl)} - ${it.routeSummary}" }
                                ?: state.serverHost
                            if (sub.isNotBlank()) {
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        if (showBack) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                            }
                        } else if (onOpenMenu != null) {
                            IconButton(onClick = onOpenMenu) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Open menu")
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onSyncAll) {
                            Icon(Icons.Rounded.Sync, contentDescription = "Sync now")
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!notifAllowed) {
                    item {
                        CloudreveCard(
                            borderColor = CloudrevePalette.warning().copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.NotificationsOff,
                                    contentDescription = null,
                                    tint = CloudrevePalette.warning(),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text("Notifications are disabled", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "Enable notifications to see live download and upload progress in the shade.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        }
                                        runCatching { context.startActivity(intent) }
                                    },
                                ) {
                                    Text("Enable")
                                }
                            }
                        }
                    }
                }

                item {
                    HeroStatusCard(
                        activeTransfers = activeTransfers,
                        issueCount = issueCount,
                        savedCount = state.savedItemCount,
                        onSyncAll = onSyncAll,
                    )
                }

                if (state.accounts.isNotEmpty()) {
                    item {
                        SectionHeading("Active routes")
                        CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                state.accounts.forEachIndexed { idx, acc ->
                                    val route = state.routes[acc.id]
                                    val accent = Color(acc.accentColor)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(accent),
                                        )
                                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                            Text(
                                                acc.displayLabel,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                route?.let {
                                                    val speed = it.activeThroughputBps?.takeIf { b -> b > 0L }
                                                        ?.let { b -> " - ${formatSize(b)}/s" }.orEmpty()
                                                    "${hostLabel(it.activeUrl)}$speed"
                                                } ?: hostLabel(acc.primaryUrl),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (route != null) {
                                            RouteBadge(route)
                                        } else {
                                            Icon(
                                                if (acc.alternateUrls.isNotEmpty()) Icons.Rounded.Lan else Icons.Rounded.Public,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    if (idx < state.accounts.lastIndex) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = onRecheckRoutes) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Re-check routes")
                                    }
                                }
                            }
                        }
                    }
                }

                if (activeTransfers > 0) {
                    item {
                        SectionHeading("Active transfers")
                        CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                state.activeDownloads.forEach { dl ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Rounded.Download,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                            Text(
                                                dl.name.ifEmpty { "Downloading..." },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                TransferNotifications.formatTransferProgress(
                                                    dl.done,
                                                    dl.total,
                                                    dl.speedBps.takeIf { it > 0L },
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            if (dl.fraction != null) {
                                                LinearProgressIndicator(
                                                    progress = { dl.fraction!! },
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
                                            }
                                        }
                                        IconButton(onClick = { onCancelDownload(dl.id) }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Cancel download")
                                        }
                                    }
                                }
                                state.uploads.forEach { upload ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Rounded.CloudUpload,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                            Text(
                                                upload.name.ifEmpty { "Waiting to upload..." },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                if (upload.size > 0) "${formatSize(upload.sent)} / ${formatSize(upload.size)} - ${CrUri.displayName(upload.parentUri)}"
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
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
                                            }
                                        }
                                        IconButton(onClick = { onCancelUpload(upload.id) }) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Cancel upload")
                                        }
                                    }
                                }
                                state.backgroundSyncs.forEach { sync ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Rounded.Sync,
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
                                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                            )
                                        }
                                    }
                                }
                                state.downloading.entries.forEach { (path, fraction) ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Rounded.Download,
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
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                                )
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
                        CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.CloudUpload,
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
                        CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                state.backupIssues.forEachIndexed { idx, issue ->
                                    BackupIssueRow(issue, onRetry = { onRetryBackupItem(issue.sha256) })
                                    if (idx < state.backupIssues.lastIndex) {
                                        HorizontalDivider(
                                            Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    SectionHeading("Folder sync")
                    val folder = state.syncFolder
                    CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.FolderOpen,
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
                                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Configure")
                                }
                                if (folder?.enabled == true && folder.treeUri != null) {
                                    TextButton(onClick = onSyncFolderNow) {
                                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Sync now")
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        SectionHeading("Server tasks")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { remoteDialogOpen = true }) {
                                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Remote URL")
                            }
                            IconButton(onClick = onRefreshTasks) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh tasks", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                        if (state.serverTasks.isEmpty()) {
                            Text(
                                if (state.serverTasksLoading) "Loading server tasks..." else "No server archive or remote download tasks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp),
                            )
                        } else {
                            Column(Modifier.padding(vertical = 4.dp)) {
                                state.serverTasks.forEachIndexed { idx, task ->
                                    val tint = when {
                                        task.isFailed -> MaterialTheme.colorScheme.error
                                        task.isActive -> MaterialTheme.colorScheme.primary
                                        else -> CloudrevePalette.success()
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    task.displayType,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                                Surface(shape = RoundedCornerShape(6.dp), color = tint.copy(alpha = 0.14f)) {
                                                    Text(
                                                        task.status,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = tint,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                            task.error?.takeIf { it.isNotBlank() }?.let { err ->
                                                Text(
                                                    err,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (task.isFailed) {
                                            IconButton(onClick = { onRetryTask(task.id) }) {
                                                Icon(Icons.Rounded.Refresh, contentDescription = "Retry task")
                                            }
                                        }
                                        if (task.isActive) {
                                            IconButton(onClick = { onCancelTask(task.id) }) {
                                                Icon(Icons.Rounded.Close, contentDescription = "Cancel task")
                                            }
                                        }
                                        if (task.isTerminal) {
                                            IconButton(onClick = { onDeleteTask(task.id) }) {
                                                Icon(Icons.Rounded.Delete, contentDescription = "Delete task", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                    if (idx < state.serverTasks.lastIndex) {
                                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    SectionHeading("Android integrations")
                    CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IntegrationRow(Icons.Rounded.FolderOpen, "Files app provider", "One root per connected drive in the system Files app")
                            IntegrationRow(Icons.Rounded.Share, "Share-target uploads", "Send files from any app straight to Cloudreve")
                            IntegrationRow(Icons.Rounded.Tune, "Quick Settings tile", "Toggle camera backup from the notification shade")
                            IntegrationRow(Icons.Rounded.CheckCircle, "Offline & download memory", "Open saved copies instantly with no re-download")
                        }
                    }
                }
            }
        }
    }

    if (remoteDialogOpen) {
        var urlsText by remember { mutableStateOf("") }
        var fileName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { remoteDialogOpen = false },
            title = { Text("Remote download") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Save into ${CrUri.displayPath(state.currentUri)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = urlsText,
                        onValueChange = { urlsText = it },
                        label = { Text("HTTP/Magnet URLs (one per line)") },
                        minLines = 2,
                        maxLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = fileName,
                        onValueChange = { fileName = it },
                        label = { Text("File name (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = urlsText.isNotBlank(),
                    onClick = {
                        val urls = urlsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        if (urls.isNotEmpty()) {
                            onAddRemoteDownload(urls, state.currentUri, fileName.trim())
                        }
                        remoteDialogOpen = false
                    },
                ) { Text("Queue") }
            },
            dismissButton = {
                TextButton(onClick = { remoteDialogOpen = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun HeroStatusCard(
    activeTransfers: Int,
    issueCount: Int,
    savedCount: Int,
    onSyncAll: () -> Unit,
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
        activeTransfers > 0 -> "$activeTransfers transfer${if (activeTransfers == 1) "" else "s"} in progress"
        issueCount > 0 -> if (issueCount == 1) "1 item needs attention" else "$issueCount items need attention"
        else -> "Everything is up to date"
    }
    val detail = when {
        issueCount > 0 -> "Review failed or missing backup items below to retry."
        activeTransfers > 0 -> "Downloads and uploads continue in the background."
        else -> "No pending errors. Local copies open instantly."
    }

    CloudreveCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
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
                    MetricPill("Saved", savedCount.toString(), CloudrevePalette.success())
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
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = tint)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BackupIssueRow(issue: BackupLedger.Item, onRetry: () -> Unit) {
    val isMissing = issue.state == BackupLedger.State.MISSING
    val tint = if (isMissing) CloudrevePalette.warning() else MaterialTheme.colorScheme.error
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (isMissing) Icons.Rounded.WarningAmber else Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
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
            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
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
            Icons.Rounded.CheckCircle,
            contentDescription = "Enabled",
            tint = CloudrevePalette.success(),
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
