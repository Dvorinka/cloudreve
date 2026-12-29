package org.cloudreve.android.ui.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.ui.files.transfers.PendingUpload
import org.cloudreve.android.ui.files.transfers.UploadConflictDialog
import org.cloudreve.android.ui.preview.PreviewScreen
import org.cloudreve.android.ui.preview.previewKindOf
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.UploadWorker
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    viewModel: FilesViewModel,
    onOpenSettings: () -> Unit,
    onAddAccount: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()

    var mkdirOpen by remember { mutableStateOf(false) }
    var addSheetOpen by remember { mutableStateOf(false) }
    var drivePickerOpen by remember { mutableStateOf(false) }
    var sheetTarget by remember { mutableStateOf<FileObject?>(null) }
    var preview by remember { mutableStateOf<Pair<List<FileObject>, Int>?>(null) }
    var renameTarget by remember { mutableStateOf<FileObject?>(null) }
    var deleteTarget by remember { mutableStateOf<FileObject?>(null) }
    var deleteSelectedOpen by remember { mutableStateOf(false) }
    var deleteForeverTarget by remember { mutableStateOf<List<String>?>(null) }
    var movePick by remember { mutableStateOf<Pair<List<String>, Boolean>?>(null) }
    var searchOpenedFrom by remember { mutableStateOf<String?>(null) }
    val searchFocus = remember { FocusRequester() }

    val inSearch = state.searchQuery != null

    var pendingUpload by remember { mutableStateOf<PendingUpload?>(null) }
    val haptics = LocalHapticFeedback.current

    val uploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val names = uris.map { UploadWorker.displayName(context, it) }
        val existing = state.files.map { it.name }.toSet()
        val pending = PendingUpload(uris, names, state.currentUri, existing)
        if (pending.conflicts.isEmpty()) {
            UploadWorker.enqueue(
                context = context,
                uris = uris,
                parentUri = state.currentUri,
                names = names,
                accountId = state.activeAccountId,
            )
        } else {
            pendingUpload = pending
        }
    }

    LaunchedEffect(Unit) { if (!state.home && state.activeTab == AppTab.FILES) viewModel.refresh() }

    LaunchedEffect(state.snackbar) {
        val msg = state.snackbar ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(
            message = msg.text,
            actionLabel = msg.actionLabel,
            duration = if (msg.action != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        viewModel.consumeSnackbar()
        if (result == SnackbarResult.ActionPerformed) msg.action?.invoke()
    }

    LaunchedEffect(state.pendingOpenLocal) {
        val local = state.pendingOpenLocal ?: return@LaunchedEffect
        openWithSystem(context, local.file, local.contentUri, local.mimeType)
        viewModel.consumePendingOpenLocal()
    }

    LaunchedEffect(listState, gridState, state.effectiveMode) {
        val lastVisible = if (state.effectiveMode == ViewMode.GRID) {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
        } else {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
        }
        lastVisible.collect { last ->
            if (last == null) return@collect
            if (inSearch) {
                if (last >= state.searchResults.size - 5) viewModel.searchMore()
            } else if (state.activeTab == AppTab.FILES && last >= state.files.size - 5) {
                viewModel.loadMore()
            }
        }
    }

    LaunchedEffect(inSearch) {
        if (inSearch) runCatching { searchFocus.requestFocus() }
    }

    fun openSearch() {
        val s = state
        searchOpenedFrom = if (s.activeTab == AppTab.FILES && !s.home && !s.virtual && !CrUri.isRoot(s.currentUri)) s.currentUri else null
        viewModel.openSearch()
    }

    fun closeSearch() {
        viewModel.clearSearch()
        searchOpenedFrom = null
    }

    fun openWithSystemApp(file: FileObject) {
        viewModel.fetchForOpen(context, file) { localFile, contentUri ->
            openWithSystem(context, localFile, contentUri, null)
        }
    }

    fun openFile(file: FileObject) {
        if (previewKindOf(file) == null) {
            openWithSystemApp(file)
            return
        }
        val siblings = if (inSearch || state.activeTab != AppTab.FILES) listOf(file) else viewModel.previewableSiblings(file)
        preview = siblings to siblings.indexOfFirst { it.path == file.path }.coerceAtLeast(0)
    }

    LaunchedEffect(state.pendingOpen) {
        state.pendingOpen?.let {
            openFile(it)
            viewModel.consumePendingOpen()
        }
    }

    var shareTarget by remember { mutableStateOf<FileObject?>(null) }
    var detailsTarget by remember { mutableStateOf<FileObject?>(null) }
    fun shareLink(file: FileObject) { shareTarget = file }

    fun actionsFor(file: FileObject): FileActions = FileActions(
        onOpen = {
            when {
                state.selecting -> viewModel.toggleSelected(file)
                state.inTrash -> sheetTarget = file
                file.isFolder -> viewModel.navigateTo(file)
                else -> openFile(file)
            }
        },
        onLongPress = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            viewModel.toggleSelected(file)
        },
        onMore = { sheetTarget = file },
    )

    BackHandler(enabled = state.selecting || inSearch || state.activeTab != AppTab.HOME) {
        when {
            state.selecting -> viewModel.clearSelection()
            inSearch -> closeSearch()
            else -> viewModel.navigateUp()
        }
    }

    val showBottomBar = !state.selecting && !inSearch && preview == null && movePick == null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (state.activeTab == AppTab.OFFLINE || state.activeTab == AppTab.ACTIVITY) {
                if (inSearch) {
                    SearchTopBar(
                        text = state.searchQuery.orEmpty(),
                        onTextChange = { viewModel.search(it) },
                        onClose = { closeSearch() },
                        focus = searchFocus,
                    )
                }
            } else {
                val barMode = when {
                    state.selecting -> "select"
                    inSearch -> "search"
                    state.activeTab == AppTab.HOME -> "home"
                    else -> "folder"
                }
                AnimatedContent(
                    targetState = barMode,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "topBar",
                ) { mode ->
                    when (mode) {
                        "select" -> SelectionTopBar(
                            count = state.selected.size,
                            total = state.files.size,
                            inTrash = state.inTrash,
                            onClose = { viewModel.clearSelection() },
                            onSelectAll = { viewModel.selectAll() },
                            onMove = { movePick = state.selected.toList() to false },
                            onCopy = { movePick = state.selected.toList() to true },
                            onDelete = { if (state.inTrash) deleteForeverTarget = state.selected.toList() else deleteSelectedOpen = true },
                            onRestore = { viewModel.restore(state.selected.toList()) },
                        )
                        "search" -> SearchTopBar(
                            text = state.searchQuery.orEmpty(),
                            onTextChange = { viewModel.search(it) },
                            onClose = { closeSearch() },
                            focus = searchFocus,
                        )
                        "home" -> Unit
                        else -> FolderTopBar(
                            title = state.folderName,
                            subtitle = listOfNotNull(
                                when {
                                    state.inTrash -> "Kept for 7 days"
                                    state.virtual -> "Across all folders"
                                    CrUri.isRoot(state.currentUri) -> state.activeAccount?.displayLabel
                                    else -> CrUri.displayPath(CrUri.parent(state.currentUri))
                                },
                                state.itemCountLabel,
                            ).joinToString(" - ").ifEmpty { null },
                            showBack = true,
                            showSort = !state.virtual,
                            viewMode = state.effectiveMode,
                            sort = state.view.sort,
                            hasFavorites = state.savedItemCount > 0,
                            onBack = { viewModel.navigateUp() },
                            onSearch = { openSearch() },
                            onToggleView = { viewModel.toggleViewMode() },
                            onSort = { viewModel.sortBy(it) },
                            onSelect = { state.files.firstOrNull()?.let { viewModel.toggleSelected(it) } },
                            onRefresh = { viewModel.refresh() },
                            onFavorites = { viewModel.selectTab(AppTab.OFFLINE) },
                            onSyncActivity = { viewModel.selectTab(AppTab.ACTIVITY) },
                            onSettings = onOpenSettings,
                        )
                    }
                }
            }
        },
        bottomBar = {
            if (showBottomBar) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 0.dp,
                    ) {
                        val itemColors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        NavigationBarItem(
                            selected = state.activeTab == AppTab.HOME,
                            onClick = { viewModel.selectTab(AppTab.HOME) },
                            icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                            label = { Text("Home") },
                            colors = itemColors,
                        )
                        NavigationBarItem(
                            selected = state.activeTab == AppTab.FILES,
                            onClick = { viewModel.selectTab(AppTab.FILES) },
                            icon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                            label = { Text("Files") },
                            colors = itemColors,
                        )
                        NavigationBarItem(
                            selected = state.activeTab == AppTab.OFFLINE,
                            onClick = { viewModel.selectTab(AppTab.OFFLINE) },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (state.savedItemCount > 0) {
                                            Badge(
                                                containerColor = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                            ) {
                                                Text(state.savedItemCount.coerceAtMost(99).toString())
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.DownloadDone, contentDescription = null)
                                }
                            },
                            label = { Text("Offline") },
                            colors = itemColors,
                        )
                        NavigationBarItem(
                            selected = state.activeTab == AppTab.ACTIVITY,
                            onClick = { viewModel.selectTab(AppTab.ACTIVITY) },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        when {
                                            state.backupIssues.isNotEmpty() ->
                                                Badge(containerColor = MaterialTheme.colorScheme.error)
                                            state.activeTransferCount > 0 ->
                                                Badge(containerColor = MaterialTheme.colorScheme.primary)
                                        }
                                    },
                                ) {
                                    Icon(Icons.Rounded.Sync, contentDescription = null)
                                }
                            },
                            label = { Text("Activity") },
                            colors = itemColors,
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            val scrollingDown = rememberScrollingDown(state.effectiveMode == ViewMode.GRID, listState, gridState)
            AnimatedVisibility(
                visible = state.activeTab == AppTab.FILES && !state.virtual && !state.selecting && !inSearch && !scrollingDown,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut(),
            ) {
                FloatingActionButton(
                    onClick = { addSheetOpen = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (state.activeTab == AppTab.OFFLINE && !inSearch) {
            Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                OfflineScreen(
                    favorites = state.allFavorites,
                    downloads = state.allDownloads,
                    accounts = state.accounts,
                    showBack = false,
                    onBack = { viewModel.selectTab(AppTab.HOME) },
                    onOpenFavorite = { entry -> openWithSystem(context, File(entry.localFile), null, null) },
                    onOpenDownload = { entry ->
                        openWithSystem(
                            context,
                            entry.localPath.takeIf { it.isNotBlank() }?.let(::File),
                            entry.contentUri.takeIf { it.isNotBlank() },
                            entry.mimeType.takeIf { it.isNotBlank() },
                        )
                    },
                    onRefreshFavorite = { entry -> viewModel.refreshFavorite(context, entry) },
                    onRefreshAll = { viewModel.refreshAllFavorites(context) },
                    onRemoveFavorite = { entry -> viewModel.removeFavorite(entry) },
                    onRemoveDownload = { entry -> viewModel.removeDownloadRecord(context, entry) },
                )
            }
        } else if (state.activeTab == AppTab.ACTIVITY && !inSearch) {
            Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                SyncActivityScreen(
                    state = state,
                    showBack = false,
                    onBack = { viewModel.selectTab(AppTab.HOME) },
                    onSyncAll = { viewModel.syncAllNow(context) },
                    onRecheckRoutes = { viewModel.recheckRoutes() },
                    onCancelUpload = { id -> viewModel.cancelUpload(id) },
                    onCancelDownload = { id -> viewModel.cancelDownload(id) },
                    onBackUpNow = { viewModel.backUpNow(context) },
                    onRetryAllBackups = { viewModel.retryFailedBackups(context) },
                    onRetryBackupItem = { sha -> viewModel.retryBackupItem(context, sha) },
                    onSyncFolderNow = { viewModel.syncFolderNow(context) },
                    onOpenFolder = { uri -> viewModel.openFolder(uri) },
                    onOpenSettings = onOpenSettings,
                )
            }
        } else {
            var pulled by remember { mutableStateOf(false) }
            val busy = if (state.activeTab == AppTab.HOME) state.recentLoading else state.loading || state.revalidating
            LaunchedEffect(busy) { if (!busy) pulled = false }
            PullToRefreshBox(
                isRefreshing = pulled && busy,
                onRefresh = {
                    pulled = true
                    if (state.activeTab == AppTab.HOME) {
                        viewModel.loadRecent()
                        viewModel.loadCapacity()
                        viewModel.recheckRoutes()
                    } else {
                        viewModel.refresh()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                if (state.revalidating && !inSearch && state.activeTab == AppTab.FILES) {
                    LinearProgressIndicator(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .zIndex(1f),
                    )
                }
                val place = when {
                    inSearch -> "search"
                    state.activeTab == AppTab.HOME -> "home"
                    else -> state.currentUri
                }
                AnimatedContent(
                    targetState = place,
                    transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
                    label = "content",
                ) { shownPlace ->
                    when {
                        shownPlace != place -> Box(Modifier.fillMaxSize())
                        state.activeTab == AppTab.HOME && !inSearch -> HomeScreen(
                            state = state,
                            viewModel = viewModel,
                            onSearch = { openSearch() },
                            onOpenSettings = onOpenSettings,
                            onOpenDrivePicker = { drivePickerOpen = true },
                            onOpenSyncActivity = { viewModel.selectTab(AppTab.ACTIVITY) },
                            onOpenFile = { openFile(it) },
                            onOpenMyFiles = { viewModel.openMyFiles() },
                            onOpenDriveFiles = { id -> viewModel.switchAccount(id, openFiles = true) },
                            onOpenRecent = { viewModel.openCategory(Category.RECENT) },
                            onOpenCategory = { viewModel.openCategory(it) },
                            onOpenOffline = { viewModel.selectTab(AppTab.OFFLINE) },
                            onOpenTrash = { viewModel.openCategory(Category.TRASH) },
                            onFileMore = { sheetTarget = it },
                            onBackUpNow = { viewModel.backUpNow(context) },
                            onRetryFailedBackups = { viewModel.retryFailedBackups(context) },
                            onOpenFolder = { viewModel.openFolder(it) },
                            onAddDrive = onAddAccount,
                        )
                        inSearch -> SearchResults(
                            state = state,
                            viewModel = viewModel,
                            listState = listState,
                            openedFrom = searchOpenedFrom,
                            actionsFor = { file ->
                                FileActions(
                                    onOpen = {
                                        if (file.isFolder) {
                                            closeSearch()
                                            viewModel.navigateTo(file)
                                        } else {
                                            openFile(file)
                                        }
                                    },
                                    onLongPress = {},
                                    onMore = { sheetTarget = file },
                                )
                            },
                        )
                        state.loading && state.files.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        state.error != null -> EmptyState(
                            icon = Icons.Outlined.FolderOpen,
                            title = "Couldn't load this folder",
                            detail = state.error,
                            action = "Retry" to { viewModel.refresh() },
                        )
                        state.files.isEmpty() && state.uploadsHere.isEmpty() -> when (state.category) {
                            null -> EmptyState(
                                icon = Icons.Outlined.FolderOpen,
                                title = "This folder is empty",
                                detail = "Upload files or create a folder with the + button",
                            )
                            Category.TRASH -> EmptyState(icon = Icons.Outlined.Delete, title = "Trash is empty", detail = "Deleted items stay here for 7 days")
                            Category.RECENT -> EmptyState(icon = Icons.Outlined.History, title = "Nothing recent", detail = "Files you upload or change show up here")
                            Category.IMAGES -> EmptyState(icon = Icons.Outlined.Image, title = "No images yet")
                            Category.VIDEOS -> EmptyState(icon = Icons.Outlined.Videocam, title = "No videos yet")
                            Category.AUDIO -> EmptyState(icon = Icons.Outlined.MusicNote, title = "No audio files yet")
                            Category.DOCUMENTS -> EmptyState(icon = Icons.Outlined.Description, title = "No documents yet")
                        }
                        state.effectiveMode == ViewMode.GRID -> FileGrid(state, viewModel, gridState, ::actionsFor)
                        else -> FileList(state, viewModel, listState, ::actionsFor)
                    }
                }
            }
        }
    }

    if (drivePickerOpen) {
        ModalBottomSheet(onDismissRequest = { drivePickerOpen = false }) {
            Text(
                "Connected drives",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            if (state.accounts.size > 1) {
                ListItem(
                    modifier = Modifier.clickable {
                        drivePickerOpen = false
                        viewModel.setShowAllDrives(true)
                    },
                    headlineContent = { Text("All drives overview") },
                    supportingContent = { Text("Show ${state.accounts.size} connected servers side by side") },
                    leadingContent = {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                    trailingContent = {
                        if (state.showAllDrives) Icon(Icons.Rounded.Check, contentDescription = "Active", tint = MaterialTheme.colorScheme.primary)
                    },
                )
            }
            state.accounts.forEach { acc ->
                val accent = Color(acc.accentColor)
                val route = state.routes[acc.id]
                val selected = !state.showAllDrives && acc.id == state.activeAccountId
                ListItem(
                    modifier = Modifier.clickable {
                        drivePickerOpen = false
                        viewModel.switchAccount(acc.id, openFiles = false)
                    },
                    headlineContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(acc.displayLabel, fontWeight = FontWeight.Medium)
                            if (route != null) RouteBadge(route)
                        }
                    },
                    supportingContent = {
                        Text(hostLabel(route?.activeUrl ?: acc.primaryUrl))
                    },
                    leadingContent = {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
                        }
                    },
                    trailingContent = {
                        if (selected) Icon(Icons.Rounded.Check, contentDescription = "Active", tint = accent)
                    },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            ListItem(
                modifier = Modifier.clickable {
                    drivePickerOpen = false
                    onAddAccount()
                },
                headlineContent = { Text("Add another Cloudreve server", color = MaterialTheme.colorScheme.primary) },
                leadingContent = { Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            )
            Spacer(Modifier.height(20.dp))
        }
    }

    pendingUpload?.let { pending ->
        UploadConflictDialog(
            pending = pending,
            onResolve = { r ->
                pendingUpload = null
                UploadWorker.enqueue(
                    context = context,
                    uris = r.uris,
                    parentUri = pending.parentUri,
                    names = r.names,
                    overwrite = r.overwrite,
                    accountId = state.activeAccountId,
                )
            },
            onDismiss = { pendingUpload = null },
        )
    }

    var lastPreview by remember { mutableStateOf(preview) }
    if (preview != null) lastPreview = preview
    AnimatedVisibility(
        visible = preview != null,
        enter = fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.94f),
        exit = fadeOut(tween(180)) + scaleOut(tween(200), targetScale = 0.96f),
    ) {
        lastPreview?.let { (files, index) ->
            PreviewScreen(
                files = files,
                startIndex = index,
                viewModel = viewModel,
                downloadBadgeFor = { state.downloadBadgeFor(it) },
                onClose = { preview = null },
                onShare = { shareLink(it) },
                onDownload = { f, force -> viewModel.saveToDevice(context, f, forceRedownload = force) },
                onOpenWith = { openWithSystemApp(it) },
                onDelete = { preview = null; deleteTarget = it },
            )
        }
    }

    if (addSheetOpen) {
        ModalBottomSheet(onDismissRequest = { addSheetOpen = false }) {
            ListItem(
                modifier = Modifier.clickable {
                    addSheetOpen = false
                    uploadLauncher.launch(arrayOf("*/*"))
                },
                headlineContent = { Text("Upload files") },
                supportingContent = { Text("Into ${state.folderName}") },
                leadingContent = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
            )
            ListItem(
                modifier = Modifier.clickable {
                    addSheetOpen = false
                    mkdirOpen = true
                },
                headlineContent = { Text("New folder") },
                leadingContent = { Icon(Icons.Rounded.CreateNewFolder, contentDescription = null) },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    detailsTarget?.let { file ->
        DetailsSheet(file = file, thumbUrl = rememberThumbUrl(viewModel, file), onDismiss = { detailsTarget = null })
    }

    shareTarget?.let { file ->
        ShareLinkSheet(
            file = file,
            thumbUrl = rememberThumbUrl(viewModel, file),
            createLink = { pw, exp, dl -> viewModel.shareLink(file, pw, exp, dl) },
            onDismiss = { shareTarget = null },
            onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
        )
    }

    sheetTarget?.let { file ->
        FileActionSheet(
            file = file,
            thumbUrl = rememberThumbUrl(viewModel, file),
            isFavorite = CrUri.canonical(file.path) in state.favoritePaths,
            downloadBadge = state.downloadBadgeFor(file),
            onDismiss = { sheetTarget = null },
            onOpen = { sheetTarget = null; if (file.isFolder) viewModel.navigateTo(file) else openFile(file) },
            onOpenLocal = {
                sheetTarget = null
                openWithSystemApp(file)
            },
            onShare = { sheetTarget = null; shareLink(file) },
            onDownload = {
                sheetTarget = null
                viewModel.saveToDevice(context, file, forceRedownload = false)
            },
            onRedownload = {
                sheetTarget = null
                viewModel.saveToDevice(context, file, forceRedownload = true)
            },
            onToggleFavorite = { sheetTarget = null; viewModel.toggleFavorite(context, file) },
            onRename = { sheetTarget = null; renameTarget = file },
            onDelete = { sheetTarget = null; deleteTarget = file },
            onSelect = { sheetTarget = null; viewModel.toggleSelected(file) },
            onMove = { sheetTarget = null; movePick = listOf(file.path) to false },
            onCopy = { sheetTarget = null; movePick = listOf(file.path) to true },
            onDetails = { sheetTarget = null; detailsTarget = file },
            inTrash = state.inTrash,
            onRestore = { sheetTarget = null; viewModel.restore(listOf(file.path)) },
            onDeleteForever = { sheetTarget = null; deleteForeverTarget = listOf(file.path) },
            onShowInFolder = if (!state.inTrash && (state.activeTab == AppTab.HOME || state.virtual || inSearch)) ({
                sheetTarget = null
                if (inSearch) closeSearch()
                viewModel.navigateTo(FileObject(type = 1, path = CrUri.parent(file.path)))
            }) else null,
        )
    }

    var lastPick by remember { mutableStateOf(movePick) }
    if (movePick != null) lastPick = movePick
    AnimatedVisibility(
        visible = movePick != null,
        enter = slideInVertically(tween(260)) { it / 4 } + fadeIn(tween(200)),
        exit = slideOutVertically(tween(200)) { it / 4 } + fadeOut(tween(160)),
    ) {
        lastPick?.let { (paths, copy) ->
            FolderPicker(
                title = if (copy) "Copy to" else "Move to",
                confirmLabel = if (copy) "Copy to" else "Move to",
                startUri = state.currentUri,
                excluded = if (copy) emptySet() else paths.toSet(),
                loadFolders = { viewModel.listFolders(it) },
                onCreateFolder = { parent, name -> viewModel.mkdirIn(parent, name) },
                onPick = { dst ->
                    movePick = null
                    viewModel.moveTo(paths, dst, copy)
                },
                onDismiss = { movePick = null },
            )
        }
    }

    if (mkdirOpen) {
        NameDialog(
            title = "New folder",
            label = "Folder name",
            confirm = "Create",
            onConfirm = {
                viewModel.mkdir(it)
                mkdirOpen = false
            },
            onDismiss = { mkdirOpen = false },
        )
    }

    renameTarget?.let { file ->
        NameDialog(
            title = "Rename",
            label = "New name",
            initial = file.name,
            selectEnd = if (file.isFolder) file.name.length else file.name.lastIndexOf('.').takeIf { it > 0 } ?: file.name.length,
            confirm = "Rename",
            onConfirm = {
                viewModel.rename(file, it)
                renameTarget = null
            },
            onDismiss = { renameTarget = null },
        )
    }

    deleteTarget?.let { file ->
        ConfirmDeleteDialog(
            title = "Delete ${file.name}?",
            onConfirm = {
                viewModel.delete(file)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null },
        )
    }

    deleteForeverTarget?.let { paths ->
        val n = paths.size
        AlertDialog(
            onDismissRequest = { deleteForeverTarget = null },
            title = { Text("Delete $n item${if (n == 1) "" else "s"} forever?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteForever(paths); deleteForeverTarget = null }) {
                    Text("Delete forever", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteForeverTarget = null }) { Text("Cancel") } },
        )
    }

    if (deleteSelectedOpen) {
        val n = state.selected.size
        ConfirmDeleteDialog(
            title = "Delete $n item${if (n == 1) "" else "s"}?",
            onConfirm = {
                viewModel.deleteSelected()
                deleteSelectedOpen = false
            },
            onDismiss = { deleteSelectedOpen = false },
        )
    }
}

@Composable
private fun rememberScrollingDown(
    useGrid: Boolean,
    listState: LazyListState,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
): Boolean {
    var down by remember { mutableStateOf(false) }
    LaunchedEffect(useGrid) {
        var lastIndex = 0
        var lastOffset = 0
        snapshotFlow {
            if (useGrid) gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
            else listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collect { (index, offset) ->
            val movingDown = index > lastIndex || (index == lastIndex && offset > lastOffset + 4)
            val movingUp = index < lastIndex || (index == lastIndex && offset < lastOffset - 4)
            if (movingDown) down = true else if (movingUp || (index == 0 && offset == 0)) down = false
            lastIndex = index
            lastOffset = offset
        }
    }
    return down
}

private fun openWithSystem(
    context: Context,
    local: File?,
    contentUriString: String?,
    mimeHint: String?,
) {
    val uri: Uri = when {
        local != null && local.isFile ->
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local)
        !contentUriString.isNullOrBlank() ->
            Uri.parse(contentUriString)
        else -> return
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeHint?.takeIf { it.isNotBlank() } ?: context.contentResolver.getType(uri) ?: "*/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
