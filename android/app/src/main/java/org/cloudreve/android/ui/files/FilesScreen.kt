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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.automirrored.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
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
import androidx.compose.material3.rememberDrawerState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.api.ShareItem
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.ui.files.transfers.PendingUpload
import org.cloudreve.android.ui.files.transfers.UploadConflictDialog
import org.cloudreve.android.ui.preview.PreviewScreen
import org.cloudreve.android.ui.preview.previewKindOf
import org.cloudreve.android.ui.theme.CloudreveCard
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
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()

    var mkdirOpen by remember { mutableStateOf(false) }
    var newFileDefault by remember { mutableStateOf<String?>(null) }
    var addSheetOpen by remember { mutableStateOf(false) }
    var drivePickerOpen by remember { mutableStateOf(false) }
    var sheetTarget by remember { mutableStateOf<FileObject?>(null) }
    var preview by remember { mutableStateOf<Pair<List<FileObject>, Int>?>(null) }
    var renameTarget by remember { mutableStateOf<FileObject?>(null) }
    var deleteTarget by remember { mutableStateOf<FileObject?>(null) }
    var deleteSelectedOpen by remember { mutableStateOf(false) }
    var deleteForeverTarget by remember { mutableStateOf<List<String>?>(null) }
    var emptyTrashConfirmOpen by remember { mutableStateOf(false) }
    var movePick by remember { mutableStateOf<Pair<List<String>, Boolean>?>(null) }
    var extractTarget by remember { mutableStateOf<FileObject?>(null) }
    var compressPaths by remember { mutableStateOf<List<String>?>(null) }
    var versionsTarget by remember { mutableStateOf<FileObject?>(null) }
    var shareTarget by remember { mutableStateOf<FileObject?>(null) }
    var editingShare by remember { mutableStateOf<ShareItem?>(null) }
    var detailsTarget by remember { mutableStateOf<FileObject?>(null) }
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

    LaunchedEffect(Unit) { if (state.activeTab == AppTab.FILES && state.files.isEmpty()) viewModel.refresh() }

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
            } else if (state.activeTab == AppTab.FILES && !state.showAllDrives && last >= state.files.size - 5) {
                viewModel.loadMore()
            }
        }
    }

    LaunchedEffect(inSearch) {
        if (inSearch) runCatching { searchFocus.requestFocus() }
    }

    fun openSearch() {
        val s = state
        searchOpenedFrom = if (s.activeTab == AppTab.FILES && !s.virtual && !CrUri.isRoot(s.currentUri)) s.currentUri else null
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

    fun shareLink(file: FileObject) {
        editingShare = null
        shareTarget = file
    }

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

    val canGoBack = drawerState.isOpen || state.selecting || inSearch || state.showAllDrives ||
        state.activeTab != AppTab.FILES || state.virtual || !CrUri.isRoot(state.currentUri)

    BackHandler(enabled = canGoBack) {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            state.selecting -> viewModel.clearSelection()
            inSearch -> closeSearch()
            else -> viewModel.navigateUp()
        }
    }

    val showBottomBar = !state.selecting && !inSearch && preview == null && movePick == null && extractTarget == null
    val atExplorerRoot = state.activeTab == AppTab.FILES && !state.showAllDrives && state.category == null && CrUri.isRoot(state.currentUri)
    val openDrawer: () -> Unit = { scope.launch { drawerState.open() } }
    val closeDrawer: () -> Unit = { scope.launch { drawerState.close() } }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = preview == null && movePick == null && extractTarget == null,
        drawerContent = {
            CloudreveDrawer(
                state = state,
                onSelectMyFiles = {
                    closeDrawer()
                    viewModel.openMyFiles()
                },
                onSelectCategory = { cat ->
                    closeDrawer()
                    viewModel.openCategory(cat)
                },
                onSelectTab = { tab ->
                    closeDrawer()
                    viewModel.selectTab(tab)
                },
                onSwitchDrive = { id ->
                    closeDrawer()
                    viewModel.switchAccount(id, openFiles = true)
                },
                onShowAllDrives = {
                    closeDrawer()
                    viewModel.setShowAllDrives(true)
                    if (state.activeTab != AppTab.FILES) viewModel.selectTab(AppTab.FILES)
                },
                onAddDrive = {
                    closeDrawer()
                    onAddAccount()
                },
                onOpenSettings = {
                    closeDrawer()
                    onOpenSettings()
                },
            )
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                when {
                    state.activeTab == AppTab.SHARES || state.activeTab == AppTab.OFFLINE || state.activeTab == AppTab.ACTIVITY -> {
                        if (inSearch) {
                            SearchTopBar(
                                text = state.searchQuery.orEmpty(),
                                onTextChange = { viewModel.search(it) },
                                onClose = { closeSearch() },
                                focus = searchFocus,
                            )
                        }
                    }
                    else -> {
                        val barMode = when {
                            state.selecting -> "select"
                            inSearch -> "search"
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
                                    onCompress = { compressPaths = state.selected.toList() },
                                    onDelete = { if (state.inTrash) deleteForeverTarget = state.selected.toList() else deleteSelectedOpen = true },
                                    onRestore = { viewModel.restore(state.selected.toList()) },
                                )
                                "search" -> SearchTopBar(
                                    text = state.searchQuery.orEmpty(),
                                    onTextChange = { viewModel.search(it) },
                                    onClose = { closeSearch() },
                                    focus = searchFocus,
                                )
                                else -> FolderTopBar(
                                    title = if (state.showAllDrives) "All drives" else state.folderName,
                                    subtitle = if (state.showAllDrives) {
                                        "${state.accounts.size} connected servers"
                                    } else {
                                        listOfNotNull(
                                            when {
                                                state.inTrash -> "Kept for 7 days"
                                                state.virtual -> "Across all folders"
                                                CrUri.isRoot(state.currentUri) -> state.activeAccount?.displayLabel
                                                else -> CrUri.displayPath(CrUri.parent(state.currentUri))
                                            },
                                            state.itemCountLabel,
                                        ).joinToString(" - ").ifEmpty { null }
                                    },
                                    showBack = !atExplorerRoot && !state.showAllDrives,
                                    showSort = !state.virtual && !state.showAllDrives,
                                    viewMode = state.effectiveMode,
                                    sort = state.view.sort,
                                    hasFavorites = state.savedItemCount > 0,
                                    inTrash = state.inTrash,
                                    activeAccount = state.activeAccount,
                                    activeRoute = state.activeRoute,
                                    onOpenMenu = openDrawer,
                                    onOpenDrivePicker = { drivePickerOpen = true },
                                    onBack = { viewModel.navigateUp() },
                                    onSearch = { openSearch() },
                                    onToggleView = { viewModel.toggleViewMode() },
                                    onSort = { viewModel.sortBy(it) },
                                    onSelect = { state.files.firstOrNull()?.let { viewModel.toggleSelected(it) } },
                                    onRefresh = {
                                        viewModel.refresh()
                                        viewModel.recheckRoutes()
                                    },
                                    onFavorites = { viewModel.selectTab(AppTab.OFFLINE) },
                                    onShares = { viewModel.selectTab(AppTab.SHARES) },
                                    onEmptyTrash = if (state.inTrash && state.files.isNotEmpty()) ({ emptyTrashConfirmOpen = true }) else null,
                                    onSyncActivity = { viewModel.selectTab(AppTab.ACTIVITY) },
                                    onSettings = onOpenSettings,
                                )
                            }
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
                                selected = state.activeTab == AppTab.FILES,
                                onClick = { viewModel.selectTab(AppTab.FILES) },
                                icon = { Icon(Icons.Rounded.Folder, contentDescription = null) },
                                label = { Text("Files") },
                                colors = itemColors,
                            )
                            NavigationBarItem(
                                selected = state.activeTab == AppTab.SHARES,
                                onClick = { viewModel.selectTab(AppTab.SHARES) },
                                icon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                                label = { Text("Shares") },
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
                    visible = state.activeTab == AppTab.FILES && !state.showAllDrives && !state.virtual && !state.selecting && !inSearch && !scrollingDown,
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
            when {
                state.activeTab == AppTab.SHARES && !inSearch -> {
                    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                        SharesScreen(
                            shares = state.shares,
                            loading = state.sharesLoading,
                            error = state.sharesError,
                            onOpenMenu = openDrawer,
                            onRefresh = { viewModel.loadShares() },
                            onEditShare = { share ->
                                editingShare = share
                                shareTarget = FileObject(
                                    id = share.id,
                                    name = share.name,
                                    path = share.sourceUri.ifBlank { CrUri.join(CrUri.MY_PREFIX, share.name) },
                                    type = if (share.isFolder) 1 else 0,
                                    size = share.size,
                                )
                            },
                            onDeleteShare = { share -> viewModel.deleteShare(share) },
                            onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
                        )
                    }
                }
                state.activeTab == AppTab.OFFLINE && !inSearch -> {
                    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                        OfflineScreen(
                            favorites = state.allFavorites,
                            downloads = state.allDownloads,
                            accounts = state.accounts,
                            showBack = false,
                            onOpenMenu = openDrawer,
                            onBack = { viewModel.selectTab(AppTab.FILES) },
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
                }
                state.activeTab == AppTab.ACTIVITY && !inSearch -> {
                    Box(Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding())) {
                        SyncActivityScreen(
                            state = state,
                            showBack = false,
                            onOpenMenu = openDrawer,
                            onBack = { viewModel.selectTab(AppTab.FILES) },
                            onSyncAll = { viewModel.syncAllNow(context) },
                            onRecheckRoutes = { viewModel.recheckRoutes() },
                            onRefreshTasks = { viewModel.loadServerTasks() },
                            onAddRemoteDownload = { urls, dst, name -> viewModel.createRemoteDownload(urls, dst, name) },
                            onRetryTask = { id -> viewModel.retryServerTask(id) },
                            onCancelTask = { id -> viewModel.cancelServerTask(id) },
                            onDeleteTask = { id -> viewModel.deleteServerTask(id) },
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
                }
                else -> {
                    var pulled by remember { mutableStateOf(false) }
                    val busy = state.loading || state.revalidating
                    LaunchedEffect(busy) { if (!busy) pulled = false }
                    PullToRefreshBox(
                        isRefreshing = pulled && busy,
                        onRefresh = {
                            pulled = true
                            viewModel.refresh()
                            viewModel.recheckRoutes()
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            if (!inSearch) {
                                if (state.accounts.size > 1) {
                                    CompactDriveSwitcherRow(
                                        accounts = state.accounts,
                                        routes = state.routes,
                                        activeAccountId = state.activeAccountId,
                                        showAllDrives = state.showAllDrives,
                                        onSelectAll = { viewModel.setShowAllDrives(true) },
                                        onSelectDrive = { id -> viewModel.switchAccount(id, openFiles = true) },
                                    )
                                }
                                if (!state.showAllDrives) {
                                    BreadcrumbBar(
                                        currentUri = state.currentUri,
                                        category = state.category,
                                        activeRoute = state.activeRoute,
                                        onNavigate = { uri -> viewModel.openFolder(uri) },
                                        onMyFiles = { viewModel.openMyFiles() },
                                    )
                                    CategoryChipsRow(
                                        activeCategory = state.category,
                                        showAllDrives = state.showAllDrives,
                                        onMyFiles = { viewModel.openMyFiles() },
                                        onCategory = { cat -> viewModel.openCategory(cat) },
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(top = 4.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                            if (state.revalidating && !inSearch) {
                                LinearProgressIndicator(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .zIndex(1f),
                                )
                            }
                            val place = when {
                                inSearch -> "search"
                                state.showAllDrives -> "all_drives"
                                else -> state.currentUri
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                AnimatedContent(
                                    targetState = place,
                                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                                    label = "content",
                                ) { shownPlace ->
                                    when {
                                        shownPlace != place -> Box(Modifier.fillMaxSize())
                                        state.showAllDrives && !inSearch -> AllDrivesOverview(
                                            state = state,
                                            onOpenDrive = { id -> viewModel.switchAccount(id, openFiles = true) },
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
                        viewModel.switchAccount(acc.id, openFiles = true)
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
                isFavoriteFor = { CrUri.canonical(it.path) in state.favoritePaths },
                onClose = { preview = null },
                onShare = { shareLink(it) },
                onDownload = { f, force -> viewModel.saveToDevice(context, f, forceRedownload = force) },
                onToggleFavorite = { f -> viewModel.toggleFavorite(context, f) },
                onVersions = { f -> versionsTarget = f },
                onRename = { f -> renameTarget = f },
                onMove = { f -> movePick = listOf(f.path) to false },
                onDetails = { f -> detailsTarget = f },
                onExtract = { f -> extractTarget = f },
                onOpenWith = { openWithSystemApp(it) },
                onDelete = { preview = null; deleteTarget = it },
                onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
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
            ListItem(
                modifier = Modifier.clickable {
                    addSheetOpen = false
                    newFileDefault = "notes.md"
                },
                headlineContent = { Text("New Markdown file") },
                leadingContent = { Icon(Icons.AutoMirrored.Rounded.NoteAdd, contentDescription = null) },
            )
            ListItem(
                modifier = Modifier.clickable {
                    addSheetOpen = false
                    newFileDefault = "note.txt"
                },
                headlineContent = { Text("New text file") },
                leadingContent = { Icon(Icons.Rounded.Description, contentDescription = null) },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    detailsTarget?.let { file ->
        DetailsSheet(file = file, thumbUrl = rememberThumbUrl(viewModel, file), onDismiss = { detailsTarget = null })
    }

    versionsTarget?.let { file ->
        VersionsSheet(
            file = file,
            loadExtended = { viewModel.fileInfoExtended(file.path) },
            onRestore = { version -> viewModel.setCurrentVersion(file.path, version) },
            onDelete = { version -> viewModel.deleteVersion(file.path, version) },
            onDismiss = { versionsTarget = null },
            onMessage = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
        )
    }

    shareTarget?.let { file ->
        val existing = editingShare
        ShareLinkSheet(
            file = file,
            thumbUrl = rememberThumbUrl(viewModel, file),
            existingShare = existing,
            onSubmit = { params ->
                if (existing != null) viewModel.editShare(existing, params)
                else viewModel.createShare(file, params)
            },
            onDismiss = {
                shareTarget = null
                editingShare = null
            },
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
            onVersions = { sheetTarget = null; versionsTarget = file },
            onExtract = { sheetTarget = null; extractTarget = file },
            onCompress = { sheetTarget = null; compressPaths = listOf(file.path) },
            onDetails = { sheetTarget = null; detailsTarget = file },
            inTrash = state.inTrash,
            onRestore = { sheetTarget = null; viewModel.restore(listOf(file.path)) },
            onDeleteForever = { sheetTarget = null; deleteForeverTarget = listOf(file.path) },
            onShowInFolder = if (!state.inTrash && (state.virtual || inSearch)) ({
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

    extractTarget?.let { archive ->
        FolderPicker(
            title = "Extract ${archive.name}",
            confirmLabel = "Extract here",
            startUri = CrUri.parent(archive.path),
            excluded = emptySet(),
            loadFolders = { viewModel.listFolders(it) },
            onCreateFolder = { parent, name -> viewModel.mkdirIn(parent, name) },
            onPick = { dst ->
                extractTarget = null
                viewModel.createExtractTask(archive.path, dst)
            },
            onDismiss = { extractTarget = null },
        )
    }

    compressPaths?.let { paths ->
        val defaultName = if (paths.size == 1) {
            CrUri.fileName(paths.first()).substringBeforeLast('.') + ".zip"
        } else {
            "archive.zip"
        }
        NameDialog(
            title = "Compress to ZIP",
            label = "Archive file name",
            initial = defaultName,
            selectEnd = defaultName.lastIndexOf('.').takeIf { it > 0 } ?: defaultName.length,
            confirm = "Compress",
            onConfirm = { name ->
                val clean = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"
                val dst = CrUri.join(if (state.virtual) CrUri.MY_PREFIX else state.currentUri, clean)
                viewModel.createArchiveTask(paths, dst)
                viewModel.clearSelection()
                compressPaths = null
            },
            onDismiss = { compressPaths = null },
        )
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

    newFileDefault?.let { initial ->
        NameDialog(
            title = "New file",
            label = "File name",
            initial = initial,
            selectEnd = initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length,
            confirm = "Create",
            onConfirm = { name ->
                newFileDefault = null
                viewModel.createEmptyFile(name) { created ->
                    if (created != null) openFile(created)
                }
            },
            onDismiss = { newFileDefault = null },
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

    if (emptyTrashConfirmOpen) {
        AlertDialog(
            onDismissRequest = { emptyTrashConfirmOpen = false },
            title = { Text("Empty trash?") },
            text = { Text("All items in Trash will be permanently deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    emptyTrashConfirmOpen = false
                    viewModel.emptyTrash()
                }) {
                    Text("Empty trash", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { emptyTrashConfirmOpen = false }) { Text("Cancel") } },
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
private fun AllDrivesOverview(
    state: FilesUiState,
    onOpenDrive: (String) -> Unit,
    onAddDrive: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(state.accounts, key = { it.id }) { acc ->
            val accent = Color(acc.accentColor)
            val route = state.routes[acc.id]
            val cap = state.capacitiesByAccount[acc.id]
            val fraction = if (cap != null && cap.total > 0) (cap.used.toFloat() / cap.total.toFloat()).coerceIn(0f, 1f) else 0f
            CloudreveCard(
                onClick = { onOpenDrive(acc.id) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(accent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(accent))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                acc.displayLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                hostLabel(route?.activeUrl ?: acc.primaryUrl),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        route?.let { RouteBadge(it) }
                    }
                    if (cap != null && cap.total > 0) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            color = accent,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            gapSize = 0.dp,
                            drawStopIndicator = {},
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp)),
                        )
                        Text(
                            "${formatSize(cap.used)} of ${formatSize(cap.total)} used",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item {
            CloudreveCard(
                onClick = onAddDrive,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("Connect another Cloudreve server", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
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
