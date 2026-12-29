package org.cloudreve.android.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.cloudreve.android.CloudreveApp
import org.cloudreve.android.api.CapacityResponse
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.BackupStats
import org.cloudreve.android.data.CameraUploadSettings
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.RoutingMode
import org.cloudreve.android.data.SyncFolderSettings
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.data.normalizeEndpointUrl
import org.cloudreve.android.data.sanitizeAlternateUrls
import org.cloudreve.android.network.RouteState
import org.cloudreve.android.ui.files.RouteBadge
import org.cloudreve.android.ui.files.formatSize
import org.cloudreve.android.ui.files.transfers.PhotoBackupCard
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.ui.theme.CloudrevePalette
import org.cloudreve.android.work.CameraUploadWorker
import org.cloudreve.android.work.SyncFolderWorker
import org.cloudreve.android.work.TaskPollWorker
import org.cloudreve.android.work.TransferNotifications
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onSignOut: () -> Unit,
    onAddAccount: () -> Unit = {},
    onSwitchAccount: (String) -> Unit = {},
    onOpenRemoteFolder: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as CloudreveApp
    val camera = app.cameraUploadSettings
    val notify = app.taskNotifySettings
    val sync = app.syncFolderSettings
    val scope = rememberCoroutineScope()

    val accounts by app.accountStore.accounts.collectAsState(initial = emptyList())
    val activeAccount by app.accountStore.activeAccount.collectAsState(initial = null)
    val routes by app.endpointRouter.routes.collectAsState()

    val cameraSnap by camera.snapshot.collectAsState(initial = null)
    val notifyEnabled by notify.enabled.collectAsState(initial = false)
    val syncSnap by sync.snapshot.collectAsState(initial = null)
    val serverUrl = activeAccount?.primaryUrl.orEmpty()
    val email = activeAccount?.userEmail.orEmpty()
    val userId = activeAccount?.userId.orEmpty()

    var avatarNonce by remember { mutableStateOf(0) }
    var avatarBusy by remember { mutableStateOf(false) }
    var avatarStatus by remember { mutableStateOf<String?>(null) }
    var editingAccount by remember { mutableStateOf<DriveAccount?>(null) }
    var confirmRemoveAccount by remember { mutableStateOf<DriveAccount?>(null) }

    var cameraFolder by remember(cameraSnap?.remoteFolder) {
        mutableStateOf(cameraSnap?.remoteFolder ?: CameraUploadSettings.DEFAULT_FOLDER)
    }
    var syncFolder by remember(syncSnap?.remoteFolder) {
        mutableStateOf(syncSnap?.remoteFolder ?: SyncFolderSettings.DEFAULT_FOLDER)
    }

    val treeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            scope.launch {
                sync.setTreeUri(uri.toString())
                sync.setRemoteFolder(syncFolder)
                sync.setEnabled(true)
                SyncFolderWorker.apply(context, syncSnap?.wifiOnly ?: true)
            }
        }
    }
    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scope.launch {
            notify.setEnabled(true)
            TaskPollWorker.apply(context)
        }
    }
    val mediaPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.all { it }) scope.launch {
            camera.setRemoteFolder(cameraFolder)
            camera.setEnabled(true)
            CameraUploadWorker.apply(context, cameraSnap?.wifiOnly ?: true)
        }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            avatarBusy = true
            avatarStatus = null
            runCatching {
                val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw Exception("Could not read the image")
                app.fileRepository.uploadAvatar(bytes.toRequestBody(mime.toMediaType()))
                avatarNonce++
            }.onSuccess { avatarStatus = "Photo updated" }
                .onFailure { avatarStatus = it.message ?: "Upload failed" }
            avatarBusy = false
        }
    }

    fun persistFolders() = scope.launch {
        camera.setRemoteFolder(cameraFolder)
        sync.setRemoteFolder(syncFolder)
    }

    BackHandler { persistFolders(); onBack() }

    var confirmSignOut by remember { mutableStateOf(false) }
    val systemNotifsAllowed = TransferNotifications.canPost(context)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = { persistFolders(); onBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionLabel("Connected drives & endpoints")
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    accounts.forEachIndexed { idx, acc ->
                        val route = routes[acc.id]
                        val accent = Color(acc.accentColor)
                        val isActive = acc.id == activeAccount?.id
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSwitchAccount(acc.id) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(accent.copy(alpha = 0.16f))
                                    .then(
                                        if (isActive) Modifier.border(1.5.dp, accent, RoundedCornerShape(10.dp))
                                        else Modifier,
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(accent))
                            }
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        acc.displayLabel,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (route != null) RouteBadge(route)
                                }
                                Text(
                                    buildString {
                                        append(hostLabel(acc.primaryUrl))
                                        if (acc.alternateUrls.isNotEmpty()) {
                                            append(" +${acc.alternateUrls.size} LAN")
                                        }
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { editingAccount = acc }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Edit endpoints", tint = MaterialTheme.colorScheme.primary)
                            }
                            if (accounts.size > 1) {
                                IconButton(onClick = { confirmRemoveAccount = acc }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "Remove drive", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                        if (idx < accounts.lastIndex) {
                            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onAddAccount)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            "Add another Cloudreve server",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            SectionLabel("Notifications")
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                if (systemNotifsAllowed) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsOff,
                                contentDescription = null,
                                tint = if (systemNotifsAllowed) CloudrevePalette.success() else CloudrevePalette.warning(),
                            )
                        },
                        headlineContent = {
                            Text(if (systemNotifsAllowed) "Transfer notifications active" else "Notifications blocked by system")
                        },
                        supportingContent = {
                            Text(
                                if (systemNotifsAllowed) "Downloads, uploads, and backups post progress and result alerts."
                                else "Open system settings to allow Cloudreve notifications.",
                            )
                        },
                        trailingContent = {
                            TextButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                    runCatching { context.startActivity(intent) }
                                },
                            ) {
                                Text(if (systemNotifsAllowed) "Channels" else "Enable")
                            }
                        },
                    )
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    SwitchRow(
                        title = "Notify on finished server tasks",
                        subtitle = "Archive extraction and remote downloads",
                        checked = notifyEnabled,
                        onCheckedChange = { want ->
                            when {
                                !want -> scope.launch {
                                    notify.setEnabled(false)
                                    TaskPollWorker.cancel(context)
                                }
                                android.os.Build.VERSION.SDK_INT >= 33 ->
                                    notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                else -> scope.launch {
                                    notify.setEnabled(true)
                                    TaskPollWorker.apply(context)
                                }
                            }
                        },
                    )
                }
            }

            SectionLabel("Photo backup")
            val stats by produceState<BackupStats.Stats?>(initialValue = null, cameraSnap) {
                value = runCatching { app.backupStats.compute() }.getOrNull()
            }
            val capacity by produceState<CapacityResponse?>(initialValue = null, activeAccount?.id) {
                value = app.fileRepository.capacity()
            }
            stats?.let { s ->
                PhotoBackupCard(
                    stats = s,
                    running = false,
                    onSyncNow = {
                        if (cameraSnap?.paused == true) scope.launch { CameraUploadWorker.resume(context) }
                        else CameraUploadWorker.syncNow(context, cameraSnap?.wifiOnly ?: true)
                    },
                    onRetryFailed = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                app.backupLedger.forget(BackupLedger.State.REJECTED)
                                app.backupLedger.forget(BackupLedger.State.MISSING)
                            }
                            if (cameraSnap?.paused == true) CameraUploadWorker.resume(context)
                            else CameraUploadWorker.syncNow(context, cameraSnap?.wifiOnly ?: true)
                        }
                    },
                    onOpenFolder = { onOpenRemoteFolder(s.remoteFolder) },
                )
            }
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(bottom = 10.dp)) {
                    SwitchRow(
                        title = "Back up new photos & videos",
                        subtitle = cameraSnap?.lastSyncAt?.takeIf { it > 0 }?.let { "Last backup ${formatDateTime(it)}" },
                        checked = cameraSnap?.enabled == true,
                        onCheckedChange = { want ->
                            if (want) mediaPermLauncher.launch(mediaPermissions())
                            else scope.launch {
                                camera.setEnabled(false)
                                CameraUploadWorker.cancel(context)
                            }
                        },
                    )
                    SwitchRow(
                        title = "Wi-Fi only",
                        checked = cameraSnap?.wifiOnly ?: true,
                        onCheckedChange = { wifiOnly ->
                            scope.launch {
                                camera.setWifiOnly(wifiOnly)
                                if (cameraSnap?.enabled == true) CameraUploadWorker.apply(context, wifiOnly)
                            }
                        },
                    )
                    SwitchRow(
                        title = "Include videos",
                        checked = cameraSnap?.includeVideos ?: true,
                        onCheckedChange = { scope.launch { camera.setIncludeVideos(it) } },
                    )
                    FolderField("Remote folder", cameraFolder) { cameraFolder = it }
                }
            }

            SectionLabel("Folder sync")
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(bottom = 12.dp)) {
                    SwitchRow(
                        title = "Mirror a local folder",
                        subtitle = syncSnap?.treeUri?.let { "Local: " + it.toUri().lastPathSegment.orEmpty() }
                            ?: "Pick a device folder to keep uploaded",
                        checked = syncSnap?.enabled == true && syncSnap?.treeUri != null,
                        onCheckedChange = { want ->
                            if (want) treeLauncher.launch(null)
                            else scope.launch {
                                sync.setEnabled(false)
                                SyncFolderWorker.cancel(context)
                            }
                        },
                    )
                    SwitchRow(
                        title = "Wi-Fi only",
                        checked = syncSnap?.wifiOnly ?: true,
                        onCheckedChange = { wifiOnly ->
                            scope.launch {
                                sync.setWifiOnly(wifiOnly)
                                if (syncSnap?.enabled == true) SyncFolderWorker.apply(context, wifiOnly)
                            }
                        },
                    )
                    FolderField("Remote folder", syncFolder) { syncFolder = it }
                    syncSnap?.lastSyncAt?.takeIf { it > 0 }?.let {
                        Text(
                            "Last folder sync ${formatDateTime(it)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    Button(
                        onClick = {
                            persistFolders()
                            if (cameraSnap?.paused == true) scope.launch { CameraUploadWorker.resume(context) }
                            else CameraUploadWorker.syncNow(context, cameraSnap?.wifiOnly ?: true)
                            if (syncSnap?.enabled == true) SyncFolderWorker.syncNow(context, syncSnap?.wifiOnly ?: true)
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Sync now")
                    }
                }
            }

            SectionLabel("Account")
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    val avatarUrl = if (userId.isEmpty() || serverUrl.isEmpty()) null
                    else "${serverUrl.trimEnd('/')}/api/v4/user/avatar/$userId?nocache=1&key=$avatarNonce"
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable(enabled = !avatarBusy) { avatarPicker.launch("image/*") },
                        headlineContent = { Text(email.ifEmpty { "Signed in" }) },
                        supportingContent = {
                            Column {
                                Text(serverUrl)
                                avatarStatus?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (it == "Photo updated") MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        },
                        leadingContent = {
                            if (avatarUrl != null) {
                                SubcomposeAsyncImage(
                                    model = ImageRequest.Builder(context).data(avatarUrl).crossfade(180).build(),
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp).clip(CircleShape),
                                    loading = { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) },
                                    error = { Icon(Icons.Rounded.AccountCircle, contentDescription = null) },
                                )
                            } else {
                                Icon(Icons.Rounded.AccountCircle, contentDescription = null)
                            }
                        },
                    )
                    capacity?.let { cap ->
                        if (cap.total > 0) {
                            val pct = (cap.used.toDouble() / cap.total * 100).toInt().coerceIn(0, 100)
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                                LinearProgressIndicator(
                                    progress = { pct / 100f },
                                    gapSize = 0.dp,
                                    drawStopIndicator = {},
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                                )
                                Text(
                                    "${formatSize(cap.used)} of ${formatSize(cap.total)} used",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { confirmSignOut = true },
                        headlineContent = { Text("Sign out of active drive", color = MaterialTheme.colorScheme.error) },
                        leadingContent = {
                            Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        },
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    editingAccount?.let { acc ->
        EndpointEditorDialog(
            account = acc,
            routeState = routes[acc.id],
            onDismiss = { editingAccount = null },
            onSave = { label, accent, primary, alternates, mode ->
                scope.launch {
                    app.accountStore.updateAppearance(acc.id, label, accent)
                    app.accountStore.updateEndpoints(acc.id, primary, alternates, mode)
                    app.accountStore.getAccount(acc.id)?.let { updated ->
                        app.endpointRouter.probeAccount(updated, force = true)
                    }
                    editingAccount = null
                }
            },
            onTest = { primary, alternates, mode ->
                val temp = acc.copy(
                    primaryUrl = normalizeEndpointUrl(primary),
                    alternateUrls = sanitizeAlternateUrls(primary, alternates),
                    routingMode = mode,
                )
                app.endpointRouter.probeAccount(temp, force = true)
            },
        )
    }

    confirmRemoveAccount?.let { acc ->
        AlertDialog(
            onDismissRequest = { confirmRemoveAccount = null },
            title = { Text("Remove ${acc.displayLabel}?") },
            text = { Text("Removes this server from this device. Files on the server are untouched.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoveAccount = null
                        scope.launch {
                            app.clientPool.evict(acc.id)
                            app.accountStore.removeAccount(acc.id)
                        }
                    },
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemoveAccount = null }) { Text("Cancel") } },
        )
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("You will need to sign in again to access this drive.") },
            confirmButton = {
                TextButton(onClick = { confirmSignOut = false; onSignOut() }) {
                    Text("Sign out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EndpointEditorDialog(
    account: DriveAccount,
    routeState: RouteState?,
    onDismiss: () -> Unit,
    onSave: (String, Long, String, List<String>, RoutingMode) -> Unit,
    onTest: suspend (String, List<String>, RoutingMode) -> RouteState,
) {
    val scope = rememberCoroutineScope()
    var label by remember(account.id) { mutableStateOf(account.displayLabel) }
    var accent by remember(account.id) { mutableLongStateOf(account.accentColor) }
    var primaryUrl by remember(account.id) { mutableStateOf(account.primaryUrl) }
    var newAlt by remember(account.id) { mutableStateOf("") }
    val alternates = remember(account.id) { mutableStateListOf(*account.alternateUrls.toTypedArray()) }
    var routingMode by remember(account.id) { mutableStateOf(account.routingMode) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf(routeState) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit drive & endpoints") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Drive name") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Highlight color", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AccountStore.DRIVE_ACCENTS.forEach { colorVal ->
                        val selected = accent == colorVal
                        Box(
                            Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(colorVal))
                                .border(
                                    width = if (selected) 2.5.dp else 0.dp,
                                    color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { accent = colorVal },
                        )
                    }
                }
                OutlinedTextField(
                    value = primaryUrl,
                    onValueChange = { primaryUrl = it },
                    label = { Text("Primary URL (public HTTPS)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Local LAN / alternate URLs", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                alternates.forEachIndexed { idx, alt ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(alt, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { alternates.removeAt(idx) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Remove URL", modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = newAlt,
                        onValueChange = { newAlt = it },
                        placeholder = { Text("10.0.0.10:5212") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val norm = normalizeEndpointUrl(newAlt)
                            if (norm.isNotBlank() && norm !in alternates) {
                                alternates.add(norm)
                                newAlt = ""
                            }
                        },
                        enabled = newAlt.isNotBlank(),
                    ) {
                        Text("Add")
                    }
                }
                Text("Routing mode", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        RoutingMode.AUTO to "Auto",
                        RoutingMode.PREFER_LOCAL to "LAN first",
                        RoutingMode.PUBLIC_ONLY to "Public",
                    ).forEach { (mode, text) ->
                        FilterChip(
                            selected = routingMode == mode,
                            onClick = { routingMode = mode },
                            label = { Text(text, maxLines = 1) },
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        val pendingList = buildList {
                            addAll(alternates)
                            if (newAlt.isNotBlank()) add(normalizeEndpointUrl(newAlt))
                        }
                        testing = true
                        scope.launch {
                            testResult = onTest(primaryUrl, pendingList, routingMode)
                            testing = false
                        }
                    },
                    enabled = !testing && primaryUrl.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (testing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (testing) "Testing..." else "Test routes & speed")
                }
                testResult?.probes?.takeIf { it.isNotEmpty() }?.let { probes ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        probes.forEach { p ->
                            val isSelected = p.url == testResult?.activeUrl
                            val ok = p.reachable && p.instanceMatched
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                    else MaterialTheme.colorScheme.outlineVariant,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        tint = if (ok) CloudrevePalette.success() else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            endpointDisplayLabel(p.url) + if (isSelected) " (active)" else "",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            when {
                                                !p.reachable -> p.error ?: "Unreachable"
                                                !p.instanceMatched -> p.error ?: "instance_id mismatch"
                                                else -> buildString {
                                                    append(if (p.isLocal) "LAN" else "Public")
                                                    p.rttMs?.let { append(" - ${it}ms") }
                                                    p.throughputBps?.takeIf { it > 0L }?.let { append(" - ${formatSize(it)}/s") }
                                                    if (p.instanceId.isNotBlank()) append(" - verified")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val finalAlts = buildList {
                        addAll(alternates)
                        if (newAlt.isNotBlank()) add(normalizeEndpointUrl(newAlt))
                    }
                    onSave(label, accent, primaryUrl, finalAlts, routingMode)
                },
                enabled = primaryUrl.isNotBlank(),
            ) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun endpointDisplayLabel(url: String): String {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return hostLabel(url)
    val host = uri.host ?: return hostLabel(url)
    val showPort = uri.port > 0 && !(uri.scheme.equals("https", true) && uri.port == 443) &&
        !(uri.scheme.equals("http", true) && uri.port == 80)
    return if (showPort) "$host:${uri.port}" else host
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, top = 6.dp),
    )
}

@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable { onCheckedChange(!checked) },
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = onCheckedChange) },
    )
}

@Composable
private fun FolderField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private fun formatDateTime(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))

private fun mediaPermissions(): Array<String> =
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            android.Manifest.permission.READ_MEDIA_IMAGES,
            android.Manifest.permission.READ_MEDIA_VIDEO,
        )
    } else {
        arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }
