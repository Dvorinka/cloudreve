package org.cloudreve.android.ui.files

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.cloudreve.android.api.AccountClientPool
import org.cloudreve.android.api.ArchivedEntry
import org.cloudreve.android.api.CapacityResponse
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.api.FolderView
import org.cloudreve.android.api.ShareItem
import org.cloudreve.android.api.TaskItem
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.ApiException
import org.cloudreve.android.data.BackupStats
import org.cloudreve.android.data.CameraUploadSettings
import org.cloudreve.android.data.DownloadBadgeState
import org.cloudreve.android.data.DownloadStore
import org.cloudreve.android.data.DownloadedEntry
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.FavoriteEntry
import org.cloudreve.android.data.FavoritesStore
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.data.SessionManager
import org.cloudreve.android.data.SortBy
import org.cloudreve.android.data.SortOrder
import org.cloudreve.android.data.SyncFolderSettings
import org.cloudreve.android.data.preferences
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.data.ViewPrefs
import org.cloudreve.android.data.ViewSettings
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.data.downloadStateFor
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.network.EndpointRouter
import org.cloudreve.android.network.RouteState
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync
import org.cloudreve.android.work.CameraUploadWorker
import org.cloudreve.android.work.DownloadStatus
import org.cloudreve.android.work.DownloadWorker
import org.cloudreve.android.work.SyncFolderWorker
import org.cloudreve.android.work.UploadStatus
import org.cloudreve.android.work.UploadWorker
import java.io.File
import java.net.URLConnection
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class AppTab { FILES, SHARES, OFFLINE, ACTIVITY }

/** Files-app style categories, each a server-side search over the whole drive. */
enum class Category(val uri: String, val label: String, val filter: String? = null) {
    RECENT("${CrUri.MY_PREFIX}?type=file", "Recent", "type=file"),
    IMAGES("${CrUri.MY_PREFIX}?category=image", "Images", "category=image"),
    VIDEOS("${CrUri.MY_PREFIX}?category=video", "Videos", "category=video"),
    AUDIO("${CrUri.MY_PREFIX}?category=audio", "Audio", "category=audio"),
    DOCUMENTS("${CrUri.MY_PREFIX}?category=document", "Documents", "category=document"),
    TRASH("cloudreve://trash", "Trash");

    val gallery: Boolean get() = this == IMAGES || this == VIDEOS

    companion object {
        fun fromUri(uri: String): Category? = entries.firstOrNull { it.uri == uri }
    }
}

internal const val THUMB_TTL_MS = 50L * 60 * 1000

data class UiMessage(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

data class LocalCopy(
    val file: File? = null,
    val contentUri: String? = null,
    val mimeType: String = "*/*",
    val isStale: Boolean = false,
    val source: DownloadBadgeState = DownloadBadgeState.DOWNLOADED,
)

data class FilesUiState(
    val home: Boolean = false,
    val activeTab: AppTab = AppTab.FILES,
    val showAllDrives: Boolean = false,
    val accounts: List<DriveAccount> = emptyList(),
    val activeAccountId: String = AccountStore.DEFAULT_ACCOUNT_ID,
    val routes: Map<String, RouteState> = emptyMap(),
    val capacitiesByAccount: Map<String, CapacityResponse> = emptyMap(),
    val recent: List<FileObject> = emptyList(),
    val recentLoading: Boolean = false,
    val currentUri: String = CrUri.MY_PREFIX,
    val files: List<FileObject> = emptyList(),
    val loading: Boolean = false,
    val revalidating: Boolean = false,
    val loadingMore: Boolean = false,
    val nextToken: String? = null,
    val error: String? = null,
    val snackbar: UiMessage? = null,
    val localView: ViewPrefs = ViewPrefs(),
    val folderView: ViewPrefs? = null,
    val savingView: Boolean = false,
    val selected: Set<String> = emptySet(),
    val uploads: List<UploadStatus> = emptyList(),
    val activeDownloads: List<DownloadStatus> = emptyList(),
    val backgroundSyncs: List<BackgroundSync.Status> = emptyList(),
    val backupStats: BackupStats.Stats? = null,
    val backupIssues: List<BackupLedger.Item> = emptyList(),
    val capacity: CapacityResponse? = null,
    val serverHost: String = "",
    val syncFolder: SyncFolderSettings.Snapshot? = null,
    /** Inline open-fetch progress: canonical path -> fraction (null = indeterminate). */
    val downloading: Map<String, Float?> = emptyMap(),
    val searchQuery: String? = null,
    val searchScope: String? = null,
    val searchType: Category? = null,
    val searchResults: List<FileObject> = emptyList(),
    val searchNextToken: String? = null,
    val searchLoading: Boolean = false,
    val searchLoadingMore: Boolean = false,
    val searchError: String? = null,
    val favorites: List<FavoriteEntry> = emptyList(),
    val allFavorites: List<FavoriteEntry> = emptyList(),
    val downloads: List<DownloadedEntry> = emptyList(),
    val allDownloads: List<DownloadedEntry> = emptyList(),
    val shares: List<ShareItem> = emptyList(),
    val sharesLoading: Boolean = false,
    val sharesError: String? = null,
    val serverTasks: List<TaskItem> = emptyList(),
    val serverTasksLoading: Boolean = false,
    val pendingOpen: FileObject? = null,
    val pendingOpenLocal: LocalCopy? = null,
) {
    val view: ViewPrefs get() = folderView ?: localView
    val canChangeView: Boolean get() = !loading && !revalidating && !savingView && error == null

    val activeAccount: DriveAccount?
        get() = accounts.firstOrNull { it.id == activeAccountId } ?: accounts.firstOrNull()

    val activeRoute: RouteState?
        get() = routes[activeAccountId]

    val favoritePaths: Set<String> get() = favorites.map { CrUri.canonical(it.path) }.toSet()
    val downloadedByPath: Map<String, DownloadedEntry>
        get() = downloads.associateBy { CrUri.canonical(it.path) }
    val favoriteByPath: Map<String, FavoriteEntry>
        get() = favorites.associateBy { CrUri.canonical(it.path) }

    val savedItemCount: Int
        get() {
            val keys = buildSet {
                allFavorites.forEach { add(it.canonicalKey) }
                allDownloads.forEach { add(it.canonicalKey) }
            }
            return keys.size
        }

    val activeTransferCount: Int
        get() = uploads.size + activeDownloads.size + downloading.size + backgroundSyncs.size

    fun downloadBadgeFor(file: FileObject): DownloadBadgeState {
        if (file.isFolder) return DownloadBadgeState.NONE
        val key = CrUri.canonical(file.path)
        return downloadStateFor(
            file = file,
            downloaded = downloadedByPath[key],
            favorite = favoriteByPath[key],
        )
    }

    fun isDownloading(path: String): Boolean {
        val canonical = CrUri.canonical(path)
        return path in downloading || activeDownloads.any {
            it.accountId == activeAccountId && CrUri.canonical(it.path) == canonical
        }
    }

    fun downloadProgressFor(path: String): Float? {
        val canonical = CrUri.canonical(path)
        activeDownloads.firstOrNull {
            it.accountId == activeAccountId && CrUri.canonical(it.path) == canonical
        }?.let { return it.fraction }
        return downloading[path]
    }

    val selecting: Boolean get() = selected.isNotEmpty()
    val uploadsHere: List<UploadStatus> get() = uploads.filter { it.parentUri == currentUri }
    val category: Category? get() = Category.fromUri(currentUri)
    val virtual: Boolean get() = category != null
    val inTrash: Boolean get() = category == Category.TRASH
    val backupRunning: Boolean get() = backgroundSyncs.any { it.kind == BackgroundSync.Kind.CAMERA }

    val itemCountLabel: String?
        get() {
            if (loading && files.isEmpty()) return null
            val n = files.size
            if (n == 0 && nextToken == null) return null
            val more = if (nextToken != null) "+" else ""
            return "${"%,d".format(n)}$more item${if (n == 1 && more.isEmpty()) "" else "s"}"
        }

    val effectiveMode: ViewMode get() = if (category?.gallery == true) view.galleryMode else view.mode
    val folderName: String
        get() = category?.label ?: CrUri.displayName(currentUri)
}

class FilesViewModel(
    private val defaultRepo: FileRepository,
    private val favorites: FavoritesStore,
    private val viewSettings: ViewSettings,
    private val workManager: WorkManager,
    private val backupStats: BackupStats,
    private val cameraSettings: CameraUploadSettings,
    private val backupLedger: BackupLedger,
    private val syncFolderSettings: SyncFolderSettings? = null,
    private val sessionManager: SessionManager? = null,
    private val accountStore: AccountStore? = sessionManager?.accountStore,
    private val endpointRouter: EndpointRouter? = null,
    private val clientPool: AccountClientPool? = null,
    private val downloadStore: DownloadStore? = null,
    private val onSessionExpired: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(FilesUiState(loading = true))
    val state: StateFlow<FilesUiState> = _state

    private val thumbCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val noThumb = ConcurrentHashMap.newKeySet<String>()
    private val lastProgressAt = ConcurrentHashMap<String, Long>()

    private companion object {
        const val RECENT_COUNT = 12
        const val PREFETCH_THUMBS = 40
        const val PREFETCH_PARALLELISM = 6
        const val PROGRESS_INTERVAL_MS = 200L
        const val UNDO_MAX_PAGES = 10
    }

    private val downloadJobs = ConcurrentHashMap<String, Job>()
    private val announcedUploads = HashSet<UUID>()
    private val announcedDownloads = HashSet<UUID>()
    private val listingCache = HashMap<String, Listing>()
    private var listingGeneration = 0L
    private data class Listing(
        val files: List<FileObject>,
        val nextToken: String?,
        val sortKey: SortOrder,
        val folderView: ViewPrefs?,
    )

    private fun repo(): FileRepository {
        val pool = clientPool ?: return defaultRepo
        return pool.repositoryFor(_state.value.activeAccountId)
    }

    init {
        observeAccountsAndRoutes()
        observeUploadsAndDownloads()
        loadBackupStats()
        loadCapacity()
        viewModelScope.launch { cameraSettings.snapshot.collect { loadBackupStats() } }
        syncFolderSettings?.let { settings ->
            viewModelScope.launch {
                settings.snapshot.collect { snap ->
                    _state.value = _state.value.copy(syncFolder = snap)
                }
            }
        }
        viewModelScope.launch {
            favorites.entries.collect { list ->
                val activeId = _state.value.activeAccountId
                _state.value = _state.value.copy(
                    allFavorites = list,
                    favorites = list.filter { it.accountId == activeId },
                )
            }
        }
        downloadStore?.let { store ->
            viewModelScope.launch(Dispatchers.IO) { store.pruneMissing() }
            viewModelScope.launch {
                store.entries.collect { list ->
                    val activeId = _state.value.activeAccountId
                    _state.value = _state.value.copy(
                        allDownloads = list,
                        downloads = list.filter { it.accountId == activeId },
                    )
                }
            }
        }
        viewModelScope.launch {
            var first = true
            viewSettings.prefs.collect { prefs ->
                val current = _state.value
                _state.value = current.copy(localView = prefs)
                if (first || (current.folderView == null && prefs.sort != current.localView.sort)) refresh()
                first = false
            }
        }
    }

    private fun observeAccountsAndRoutes() {
        accountStore?.let { store ->
            viewModelScope.launch {
                store.ensureMigrated()
                store.accounts.collect { list ->
                    val signedIn = list.filter { it.isSignedIn }
                    val prevActive = _state.value.activeAccountId
                    val activeId = store.activeAccountIdNow()
                        ?.takeIf { id -> signedIn.any { it.id == id } }
                        ?: signedIn.firstOrNull()?.id
                        ?: prevActive
                    val activeAcc = signedIn.firstOrNull { it.id == activeId }
                    _state.value = _state.value.copy(
                        accounts = signedIn,
                        activeAccountId = activeId,
                        serverHost = activeAcc?.primaryUrl?.let(::hostLabel).orEmpty(),
                        favorites = _state.value.allFavorites.filter { it.accountId == activeId },
                        downloads = _state.value.allDownloads.filter { it.accountId == activeId },
                    )
                    loadAllCapacities(signedIn)
                    if (activeId != prevActive && signedIn.isNotEmpty()) {
                        onAccountSwitched()
                    }
                }
            }
            viewModelScope.launch {
                store.activeAccountId.collect { id ->
                    if (id.isNullOrBlank()) return@collect
                    if (id != _state.value.activeAccountId && _state.value.accounts.any { it.id == id }) {
                        val acc = _state.value.accounts.first { it.id == id }
                        _state.value = _state.value.copy(
                            activeAccountId = id,
                            serverHost = hostLabel(acc.primaryUrl),
                            favorites = _state.value.allFavorites.filter { it.accountId == id },
                            downloads = _state.value.allDownloads.filter { it.accountId == id },
                        )
                        onAccountSwitched()
                    }
                }
            }
        } ?: sessionManager?.let { session ->
            viewModelScope.launch {
                session.serverUrl.collect { url ->
                    _state.value = _state.value.copy(serverHost = hostLabel(url))
                }
            }
        }
        endpointRouter?.let { router ->
            viewModelScope.launch {
                router.routes.collect { map ->
                    _state.value = _state.value.copy(routes = map)
                }
            }
        }
    }

    private fun onAccountSwitched() {
        listingCache.clear()
        thumbCache.clear()
        noThumb.clear()
        _state.value = _state.value.copy(
            currentUri = CrUri.MY_PREFIX,
            folderView = null,
            files = emptyList(),
            recent = emptyList(),
            shares = emptyList(),
            sharesError = null,
            serverTasks = emptyList(),
            selected = emptySet(),
            capacity = _state.value.capacitiesByAccount[_state.value.activeAccountId],
            error = null,
        )
        loadCapacity()
        when (_state.value.activeTab) {
            AppTab.FILES -> refresh()
            AppTab.SHARES -> loadShares()
            AppTab.ACTIVITY -> loadServerTasks()
            AppTab.OFFLINE -> Unit
        }
    }

    fun switchAccount(accountId: String, openFiles: Boolean = false) {
        viewModelScope.launch {
            accountStore?.setActiveAccount(accountId)
            val acc = _state.value.accounts.firstOrNull { it.id == accountId } ?: return@launch
            _state.value = _state.value.copy(
                showAllDrives = false,
                activeAccountId = accountId,
                serverHost = hostLabel(acc.primaryUrl),
                favorites = _state.value.allFavorites.filter { it.accountId == accountId },
                downloads = _state.value.allDownloads.filter { it.accountId == accountId },
            )
            onAccountSwitched()
            if (openFiles) {
                openMyFiles()
            }
        }
    }

    fun setShowAllDrives(all: Boolean) {
        _state.value = _state.value.copy(showAllDrives = all)
        if (all) loadAllCapacities(_state.value.accounts)
    }

    fun recheckRoutes() {
        viewModelScope.launch {
            endpointRouter?.probeAll(force = true)
            _state.value = _state.value.copy(snackbar = UiMessage("Routes checked"))
        }
    }

    fun selectTab(tab: AppTab) {
        when (tab) {
            AppTab.FILES -> {
                val wasFiles = _state.value.activeTab == AppTab.FILES && !_state.value.showAllDrives
                _state.value = _state.value.copy(activeTab = AppTab.FILES, home = false, showAllDrives = false)
                if (!wasFiles || _state.value.files.isEmpty()) refresh()
            }
            AppTab.SHARES -> {
                _state.value = _state.value.copy(activeTab = AppTab.SHARES, selected = emptySet())
                loadShares()
            }
            AppTab.OFFLINE -> {
                _state.value = _state.value.copy(activeTab = AppTab.OFFLINE, selected = emptySet())
                viewModelScope.launch(Dispatchers.IO) { downloadStore?.pruneMissing() }
            }
            AppTab.ACTIVITY -> {
                _state.value = _state.value.copy(activeTab = AppTab.ACTIVITY, selected = emptySet())
                loadBackupStats()
                loadServerTasks()
            }
        }
    }

    fun refresh() {
        val request = _state.value
        val uri = request.currentUri
        val accountId = request.activeAccountId
        val cacheKey = "$accountId|$uri"
        val generation = ++listingGeneration
        val cached = listingCache[cacheKey]?.takeIf { it.folderView != null || it.sortKey == request.localView.sort }
        _state.value = request.copy(
            folderView = cached?.folderView,
            loading = cached == null,
            revalidating = cached != null,
            error = null,
            files = cached?.files ?: emptyList(),
            nextToken = cached?.nextToken,
            selected = emptySet(),
            loadingMore = false,
        )
        viewModelScope.launch {
            withContext(Dispatchers.IO) { downloadStore?.pruneMissing() }
            try {
                if (!isCurrentListing(request, generation)) return@launch
                val res = list(uri)
                if (!isCurrentListing(request, generation)) return@launch
                val folderView = res.view?.takeIf { res.viewSync && !request.virtual }?.preferences()
                val sort = (folderView ?: request.localView).sort
                val files = sortFiles(res.files, sort)
                listingCache[cacheKey] = Listing(files, res.pagination.nextToken, sort, folderView)
                _state.value = _state.value.copy(
                    folderView = folderView,
                    loading = false,
                    revalidating = false,
                    files = files,
                    nextToken = res.pagination.nextToken,
                )
                prefetchThumbs(files)
            } catch (e: Exception) {
                if (!isCurrentListing(request, generation)) return@launch
                if (!handleSessionExpiry(e)) {
                    _state.value = _state.value.copy(
                        loading = false,
                        revalidating = false,
                        error = if (cached == null) e.message else null,
                        snackbar = (if (cached != null) e.message else null).toMessage(),
                    )
                }
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val token = s.nextToken ?: return
        val uri = s.currentUri
        val accountId = s.activeAccountId
        if (s.loadingMore || s.revalidating || s.savingView) return
        val generation = listingGeneration
        _state.value = s.copy(loadingMore = true)
        viewModelScope.launch {
            try {
                val res = list(uri, token)
                if (!isCurrentListing(s, generation)) return@launch
                val files = sortFiles(_state.value.files + res.files)
                listingCache["$accountId|$uri"] = Listing(files, res.pagination.nextToken, s.view.sort, s.folderView)
                _state.value = _state.value.copy(
                    loadingMore = false,
                    files = files,
                    nextToken = res.pagination.nextToken,
                )
            } catch (e: Exception) {
                if (isCurrentListing(s, generation)) {
                    _state.value = _state.value.copy(loadingMore = false, snackbar = (e.message).toMessage())
                }
            }
        }
    }

    private fun isCurrentListing(request: FilesUiState, generation: Long): Boolean {
        val current = _state.value
        return generation == listingGeneration && current.activeAccountId == request.activeAccountId &&
            current.currentUri == request.currentUri
    }

    private suspend fun list(uri: String, token: String? = null) =
        if (Category.fromUri(uri) != null) {
            repo().list(uri, pageToken = token, orderBy = "updated_at", orderDirection = "desc")
        } else {
            // Pin subsequent pages to the first page's order, even if another device edits the view.
            val sort = if (token == null) _state.value.localView.sort else _state.value.view.sort
            repo().list(
                uri,
                pageToken = token,
                orderBy = sort.by.apiName,
                orderDirection = sort.apiDirection,
                preferView = token == null,
            )
        }

    private suspend fun handleSessionExpiry(e: Exception): Boolean {
        if (e is ApiException && e.code == ApiException.CODE_LOGIN_REQUIRED) {
            onSessionExpired()
            return true
        }
        return false
    }

    fun navigateTo(file: FileObject) {
        if (!file.isFolder) return
        _state.value = _state.value.copy(currentUri = file.path, home = false, showAllDrives = false, activeTab = AppTab.FILES)
        refresh()
    }

    fun navigateUp(): Boolean {
        val s = _state.value
        if (s.activeTab == AppTab.SHARES || s.activeTab == AppTab.OFFLINE || s.activeTab == AppTab.ACTIVITY) {
            selectTab(AppTab.FILES)
            return true
        }
        if (s.showAllDrives) {
            setShowAllDrives(false)
            return true
        }
        if (s.virtual) {
            openMyFiles()
            return true
        }
        if (CrUri.isRoot(s.currentUri)) return false
        _state.value = s.copy(currentUri = CrUri.parent(s.currentUri))
        refresh()
        return true
    }

    fun goHome() {
        openMyFiles()
    }

    fun openDeepLink(raw: String) {
        val uri = raw.trimEnd('/')
        if (uri == Category.TRASH.uri) {
            openCategory(Category.TRASH)
            return
        }
        if (!uri.startsWith(CrUri.MY_PREFIX)) return
        viewModelScope.launch {
            val file = runCatching { repo().stat(uri) }.getOrNull()
            if (file != null) {
                _state.value = _state.value.copy(
                    home = false,
                    activeTab = AppTab.FILES,
                    currentUri = CrUri.parent(uri),
                    pendingOpen = file,
                )
                refresh()
            } else {
                openFolder(uri)
            }
        }
    }

    fun consumePendingOpen() {
        _state.value = _state.value.copy(pendingOpen = null)
    }

    fun consumePendingOpenLocal() {
        _state.value = _state.value.copy(pendingOpenLocal = null)
    }

    fun openFolder(uri: String) {
        _state.value = _state.value.copy(home = false, showAllDrives = false, activeTab = AppTab.FILES, currentUri = uri)
        refresh()
    }

    fun openMyFiles() {
        _state.value = _state.value.copy(home = false, showAllDrives = false, activeTab = AppTab.FILES, currentUri = CrUri.MY_PREFIX)
        refresh()
    }

    fun openCategory(category: Category) {
        _state.value = _state.value.copy(home = false, showAllDrives = false, activeTab = AppTab.FILES, currentUri = category.uri)
        refresh()
    }

    fun loadBackupStats() {
        viewModelScope.launch {
            val stats = runCatching { backupStats.compute() }.getOrNull()
            val issues = withContext(Dispatchers.IO) {
                runCatching {
                    (backupLedger.inState(BackupLedger.State.REJECTED) +
                        backupLedger.inState(BackupLedger.State.MISSING))
                        .sortedByDescending { it.capturedAt }
                        .take(25)
                }.getOrDefault(emptyList())
            }
            _state.value = _state.value.copy(backupStats = stats, backupIssues = issues)
        }
    }

    fun loadCapacity() {
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            val cap = runCatching { repo().capacity() }.getOrNull()
            if (cap != null) {
                _state.value = _state.value.copy(
                    capacity = if (_state.value.activeAccountId == accountId) cap else _state.value.capacity,
                    capacitiesByAccount = _state.value.capacitiesByAccount + (accountId to cap),
                )
            }
        }
    }

    private fun loadAllCapacities(accounts: List<DriveAccount>) {
        val pool = clientPool ?: return
        accounts.forEach { acc ->
            viewModelScope.launch {
                val cap = runCatching { pool.repositoryFor(acc.id).capacity() }.getOrNull() ?: return@launch
                _state.value = _state.value.copy(
                    capacitiesByAccount = _state.value.capacitiesByAccount + (acc.id to cap),
                    capacity = if (_state.value.activeAccountId == acc.id) cap else _state.value.capacity,
                )
            }
        }
    }

    fun retryBackupItem(context: Context, sha256: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { backupLedger.forgetByHash(sha256) }
            kickBackup(context)
            loadBackupStats()
            _state.value = _state.value.copy(snackbar = UiMessage("Queued photo for retry"))
        }
    }

    fun syncFolderNow(context: Context) {
        val snap = _state.value.syncFolder ?: return
        if (!snap.enabled || snap.treeUri == null) return
        SyncFolderWorker.syncNow(context, snap.wifiOnly)
        _state.value = _state.value.copy(snackbar = UiMessage("Folder sync queued"))
    }

    fun syncAllNow(context: Context) {
        viewModelScope.launch {
            val cam = cameraSettings.snapshotNow()
            val folder = _state.value.syncFolder
            var kicked = 0
            if (cam.enabled) {
                kickBackup(context)
                kicked++
            }
            if (folder?.enabled == true && folder.treeUri != null) {
                SyncFolderWorker.syncNow(context, folder.wifiOnly)
                kicked++
            }
            endpointRouter?.probeAll(force = true)
            loadCapacity()
            loadBackupStats()
            _state.value = _state.value.copy(
                snackbar = UiMessage(
                    if (kicked > 0) "Sync started" else "Routes and storage refreshed",
                ),
            )
        }
    }

    fun refreshAllFavorites(context: Context) {
        val entries = _state.value.allFavorites
        if (entries.isEmpty()) return
        entries.forEach { entry ->
            DownloadWorker.enqueueKeepOffline(
                context = context,
                accountId = entry.accountId,
                path = entry.path,
                fileId = "",
                name = entry.name,
                size = entry.size,
                updatedAt = entry.remoteUpdatedAt,
                replaceExisting = true,
            )
        }
        _state.value = _state.value.copy(
            snackbar = UiMessage("Updating ${entries.size} offline file${if (entries.size == 1) "" else "s"}"),
        )
    }

    fun retryFailedBackups(context: Context) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                backupLedger.forget(BackupLedger.State.REJECTED)
                backupLedger.forget(BackupLedger.State.MISSING)
            }
            kickBackup(context)
            loadBackupStats()
        }
    }

    fun backUpNow(context: Context) {
        viewModelScope.launch { kickBackup(context) }
    }

    private suspend fun kickBackup(context: Context) {
        val snap = cameraSettings.snapshotNow()
        if (snap.paused) CameraUploadWorker.resume(context)
        else CameraUploadWorker.syncNow(context, snap.wifiOnly)
    }

    fun loadRecent() {
        val accountId = _state.value.activeAccountId
        if (_state.value.recentLoading) return
        _state.value = _state.value.copy(recentLoading = true)
        viewModelScope.launch {
            runCatching {
                repo().list(Category.RECENT.uri, orderBy = "updated_at", orderDirection = "desc", pageSize = RECENT_COUNT)
            }.onSuccess { res ->
                if (_state.value.activeAccountId == accountId) {
                    _state.value = _state.value.copy(recent = res.files.filter { !it.isFolder }, recentLoading = false)
                } else {
                    _state.value = _state.value.copy(recentLoading = false)
                }
            }.onFailure { e ->
                _state.value = _state.value.copy(recentLoading = false)
                if (!handleSessionExpiry(e as? Exception ?: Exception(e))) {
                    _state.value = _state.value.copy(snackbar = (e.message).toMessage())
                }
            }
        }
    }

    // ---- transfers --------------------------------------------------------

    private fun observeUploadsAndDownloads() {
        viewModelScope.launch {
            var wasRunning = false
            workManager.getWorkInfosByTagFlow(BackgroundSync.TAG).collect { infos ->
                val syncs = infos.mapNotNull(BackgroundSync::statusOf)
                _state.value = _state.value.copy(backgroundSyncs = syncs)
                val running = syncs.any { it.kind == BackgroundSync.Kind.CAMERA }
                if (wasRunning && !running) loadBackupStats()
                wasRunning = running
            }
        }
        viewModelScope.launch {
            workManager.getWorkInfosByTagFlow(UploadWorker.TAG).collect { infos ->
                val statuses = infos.map(UploadStatus::from)
                _state.value = _state.value.copy(uploads = statuses.filter { it.active })
                statuses.filter { !it.active && announcedUploads.add(it.id) }.forEach(::announceUpload)
                if (statuses.any { !it.active }) workManager.pruneWork()
            }
        }
        viewModelScope.launch {
            workManager.getWorkInfosByTagFlow(DownloadWorker.TAG).collect { infos ->
                val statuses = infos.map(DownloadStatus::from)
                _state.value = _state.value.copy(activeDownloads = statuses.filter { it.active })
                statuses.filter { !it.active && announcedDownloads.add(it.id) }.forEach(::announceDownload)
            }
        }
    }

    private fun announceUpload(u: UploadStatus) {
        val message = when {
            u.state == WorkInfo.State.CANCELLED -> "Upload cancelled"
            u.failed == 0 -> "Uploaded ${u.uploaded} file${if (u.uploaded == 1) "" else "s"}"
            u.uploaded == 0 -> "Upload failed" + (u.error?.let { ": $it" } ?: "")
            else -> "Uploaded ${u.uploaded}, ${u.failed} failed"
        }
        _state.value = _state.value.copy(snackbar = message.toMessage())
        if (u.uploaded > 0) {
            if (_state.value.home) loadRecent() else if (u.parentUri == _state.value.currentUri) refresh()
        }
    }

    private fun announceDownload(d: DownloadStatus) {
        val message = when {
            d.state == WorkInfo.State.CANCELLED -> "Download cancelled"
            d.state == WorkInfo.State.SUCCEEDED && d.mode == DownloadWorker.MODE_KEEP_OFFLINE -> "${d.name} available offline"
            d.state == WorkInfo.State.SUCCEEDED -> "Saved ${d.name}"
            d.state == WorkInfo.State.FAILED -> "Download failed" + (d.error?.let { ": $it" } ?: "")
            else -> return
        }
        _state.value = _state.value.copy(snackbar = message.toMessage())
    }

    fun cancelUpload(id: UUID) {
        workManager.cancelWorkById(id)
    }

    fun cancelDownload(id: UUID) {
        workManager.cancelWorkById(id)
    }

    /**
     * Resolves an existing local copy (offline favorite, remembered download, or
     * persistent app download) for [file] without touching the network.
     */
    suspend fun resolveLocalCopy(context: Context, file: FileObject): LocalCopy? = withContext(Dispatchers.IO) {
        val accountId = _state.value.activeAccountId
        val canonical = CrUri.canonical(file.path)
        val mime = URLConnection.guessContentTypeFromName(file.name) ?: "*/*"

        _state.value.favorites.firstOrNull { CrUri.canonical(it.path) == canonical }?.let { fav ->
            val f = File(fav.localFile)
            if (f.isFile && (f.length() > 0L || file.size == 0L)) {
                val stale = fav.remoteUpdatedAt.isNotBlank() && file.updatedAt.isNotBlank() && fav.remoteUpdatedAt != file.updatedAt
                return@withContext LocalCopy(
                    file = f,
                    mimeType = mime,
                    isStale = stale,
                    source = if (stale) DownloadBadgeState.STALE else DownloadBadgeState.OFFLINE,
                )
            }
        }

        _state.value.downloads.firstOrNull { CrUri.canonical(it.path) == canonical }?.let { dl ->
            val stale = downloadStateFor(file, dl, null) == DownloadBadgeState.STALE
            if (dl.localPath.isNotBlank()) {
                val f = File(dl.localPath)
                if (f.isFile && (f.length() > 0L || file.size == 0L)) {
                    return@withContext LocalCopy(
                        file = f,
                        mimeType = dl.mimeType.ifBlank { mime },
                        isStale = stale,
                        source = if (stale) DownloadBadgeState.STALE else DownloadBadgeState.DOWNLOADED,
                    )
                }
            }
            if (dl.contentUri.isNotBlank() && downloadStore?.isLocallyAvailable(dl) == true) {
                return@withContext LocalCopy(
                    contentUri = dl.contentUri,
                    mimeType = dl.mimeType.ifBlank { mime },
                    isStale = stale,
                    source = if (stale) DownloadBadgeState.STALE else DownloadBadgeState.DOWNLOADED,
                )
            }
        }

        val persistent = persistentFileFor(context, accountId, file)
        if (persistent.isFile && persistent.length() == file.size && file.size >= 0L) {
            return@withContext LocalCopy(file = persistent, mimeType = mime, source = DownloadBadgeState.DOWNLOADED)
        }
        null
    }

    /**
     * Opens a local copy immediately if remembered; otherwise downloads it into
     * persistent app storage and records it in [DownloadStore] so returning to
     * the folder highlights it and never re-downloads it.
     */
    fun fetchForOpen(context: Context, file: FileObject, onReady: (File?, String?) -> Unit) {
        downloadJobs.remove(file.path)?.let {
            it.cancel()
            return
        }
        viewModelScope.launch {
            val local = resolveLocalCopy(context, file)
            if (local != null && !local.isStale) {
                onReady(local.file, local.contentUri)
                return@launch
            }
            val accountId = _state.value.activeAccountId
            val dest = persistentFileFor(context, accountId, file)
            setDownloading(file.path, null)
            val job = viewModelScope.launch {
                try {
                    val url = repo().downloadUrl(file.path)
                    repo().downloadToFile(url, dest) { done, total ->
                        setDownloading(file.path, if (total > 0) done.toFloat() / total else null)
                    }
                    downloadStore?.put(
                        DownloadedEntry(
                            accountId = accountId,
                            path = file.path,
                            fileId = file.id,
                            name = file.name,
                            size = dest.length().takeIf { it > 0L } ?: file.size,
                            remoteUpdatedAt = file.updatedAt,
                            localPath = dest.absolutePath,
                            mimeType = URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream",
                            downloadedAt = System.currentTimeMillis(),
                            isArchive = false,
                        ),
                    )
                    onReady(dest, null)
                } catch (_: CancellationException) {
                } catch (e: Exception) {
                    _state.value = _state.value.copy(snackbar = (e.message ?: "Download failed").toMessage())
                } finally {
                    downloadJobs.remove(file.path)
                    clearDownloading(file.path)
                }
            }
            downloadJobs[file.path] = job
        }
    }

    private fun setDownloading(path: String, fraction: Float?) {
        val now = System.currentTimeMillis()
        val last = lastProgressAt[path] ?: 0L
        if (fraction != null && fraction < 1f && now - last < PROGRESS_INTERVAL_MS) return
        lastProgressAt[path] = now
        _state.value = _state.value.copy(downloading = _state.value.downloading + (path to fraction))
    }

    private fun clearDownloading(path: String) {
        lastProgressAt.remove(path)
        _state.value = _state.value.copy(downloading = _state.value.downloading - path)
    }

    private fun persistentFileFor(context: Context, accountId: String, file: FileObject): File {
        val safeName = file.name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val key = file.id.ifBlank { CrUri.canonical(file.path).hashCode().toString() }
        return File(File(File(context.filesDir, "downloads"), accountId), key).resolve(safeName)
    }

    /**
     * Enqueues a background download via [DownloadWorker] with full Android
     * progress and completion notifications. Skips re-downloading when a fresh
     * copy already exists unless [forceRedownload] is true.
     */
    fun saveToDevice(context: Context, file: FileObject, forceRedownload: Boolean = false) {
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            if (!forceRedownload && !file.isFolder) {
                val existing = resolveLocalCopy(context, file)
                if (existing != null && !existing.isStale) {
                    _state.value = _state.value.copy(
                        snackbar = UiMessage(
                            text = "${file.name} is already downloaded",
                            actionLabel = "Open",
                            action = { _state.value = _state.value.copy(pendingOpenLocal = existing) },
                        ),
                    )
                    return@launch
                }
            }
            DownloadWorker.enqueueSave(
                context = context,
                accountId = accountId,
                path = file.path,
                fileId = file.id,
                name = file.name,
                size = file.size,
                updatedAt = file.updatedAt,
                archive = file.isFolder,
                replaceExisting = forceRedownload,
            )
            _state.value = _state.value.copy(snackbar = UiMessage("Downloading ${file.name}"))
        }
    }

    /** Returns a local File or content Uri when already saved and fresh, else a remote URL. */
    suspend fun previewMediaModel(context: Context, file: FileObject): Any {
        val local = resolveLocalCopy(context, file)
        if (local != null && !local.isStale) {
            if (local.file != null) return local.file
            if (local.contentUri != null) return android.net.Uri.parse(local.contentUri)
        }
        return repo().contentUrl(file.path)
    }

    suspend fun previewUrl(file: FileObject): String = repo().contentUrl(file.path)

    /** Local copy for PDF / Text preview; reuses remembered download or fetches & records it. */
    suspend fun localCopy(context: Context, file: FileObject, onProgress: (Float?) -> Unit): File {
        val local = resolveLocalCopy(context, file)
        if (local != null && !local.isStale) {
            if (local.file != null) return local.file
            if (local.contentUri != null) {
                val copied = withContext(Dispatchers.IO) {
                    val dest = persistentFileFor(context, _state.value.activeAccountId, file)
                    dest.parentFile?.mkdirs()
                    context.contentResolver.openInputStream(android.net.Uri.parse(local.contentUri))?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                    if (dest.isFile && dest.length() > 0L) dest else null
                }
                if (copied != null) return copied
            }
        }
        val accountId = _state.value.activeAccountId
        val dest = persistentFileFor(context, accountId, file)
        val url = repo().downloadUrl(file.path)
        repo().downloadToFile(url, dest) { done, total -> onProgress(if (total > 0) done.toFloat() / total else null) }
        downloadStore?.put(
            DownloadedEntry(
                accountId = accountId,
                path = file.path,
                fileId = file.id,
                name = file.name,
                size = dest.length().takeIf { it > 0L } ?: file.size,
                remoteUpdatedAt = file.updatedAt,
                localPath = dest.absolutePath,
                mimeType = URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream",
                downloadedAt = System.currentTimeMillis(),
                isArchive = false,
            ),
        )
        return dest
    }

    // ---- view preferences -------------------------------------------------

    fun toggleViewMode() {
        val s = _state.value
        val next = if (s.effectiveMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST
        if (s.folderView != null) return saveFolderView(FolderView(view = next.name.lowercase()))
        viewModelScope.launch {
            if (s.category?.gallery == true) viewSettings.setGalleryMode(next) else viewSettings.setMode(next)
        }
    }

    fun sortBy(by: SortBy) {
        val cur = _state.value.view.sort
        val next = if (cur.by == by) cur.copy(ascending = !cur.ascending)
        else SortOrder(by, ascending = by == SortBy.NAME)
        if (_state.value.folderView != null) {
            return saveFolderView(FolderView(order = next.by.apiName, direction = next.apiDirection))
        }
        viewModelScope.launch { viewSettings.setSort(next) }
    }

    fun showGallery() = saveFolderView(FolderView(view = "gallery"))

    fun resetFolderView() = saveFolderView(FolderView(reset = true))

    private fun saveFolderView(fields: FolderView) {
        val request = _state.value
        if (!request.canChangeView || request.folderView == null || request.virtual) return
        val repository = repo()
        _state.value = request.copy(savingView = true)
        viewModelScope.launch {
            try {
                repository.patchView(request.currentUri, fields)
                // Descendants may inherit this change. Drop their cached views too.
                listingCache.keys.removeAll { it.startsWith("${request.activeAccountId}|") }
                if (_state.value.activeAccountId == request.activeAccountId) refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.activeAccountId == request.activeAccountId && !handleSessionExpiry(e)) {
                    _state.value = _state.value.copy(snackbar = UiMessage("Could not save folder view: ${e.message}"))
                }
            } finally {
                _state.value = _state.value.copy(savingView = false)
            }
        }
    }

    // ---- selection --------------------------------------------------------

    fun toggleSelected(file: FileObject) {
        val cur = _state.value.selected
        _state.value = _state.value.copy(
            selected = if (file.path in cur) cur - file.path else cur + file.path,
        )
    }

    fun toggleGroup(files: List<FileObject>) {
        val paths = files.map { it.path }
        val cur = _state.value.selected
        _state.value = _state.value.copy(selected = if (paths.all { it in cur }) cur - paths.toSet() else cur + paths)
    }

    fun selectAll(visibleFiles: List<FileObject>) {
        _state.value = _state.value.copy(selected = visibleFiles.map { it.path }.toSet())
    }

    fun clearSelection() {
        _state.value = _state.value.copy(selected = emptySet())
    }

    fun deleteSelected() = deletePaths(_state.value.selected.toList())

    fun moveTo(paths: List<String>, dst: String, copy: Boolean) {
        if (paths.isEmpty()) return
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            runCatching { repo().move(paths, dst, copy) }
                .onSuccess {
                    listingCache.remove("$accountId|$dst")
                    val n = paths.size
                    val what = "$n item${if (n == 1) "" else "s"}"
                    val where = CrUri.displayName(dst)
                    _state.value = _state.value.copy(
                        selected = emptySet(),
                        snackbar = (if (copy) "Copied $what to $where" else "Moved $what to $where").toMessage(),
                    )
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    suspend fun listFolders(uri: String): List<FileObject> = repo().listFolders(uri)

    // ---- search -----------------------------------------------------------

    private var searchJob: Job? = null

    fun openSearch() {
        val s = _state.value
        val scope = if (!s.home && !s.showAllDrives && !s.virtual && !CrUri.isRoot(s.currentUri)) s.currentUri else null
        _state.value = s.copy(searchQuery = "", searchScope = scope, searchType = null, searchResults = emptyList(), selected = emptySet())
    }

    fun setSearchScope(folder: String?) {
        _state.value = _state.value.copy(searchScope = folder)
        runSearch()
    }

    fun setSearchType(type: Category?) {
        _state.value = _state.value.copy(searchType = type)
        runSearch()
    }

    fun search(query: String) {
        _state.value = _state.value.copy(searchQuery = query)
        runSearch(debounceMs = 300)
    }

    private fun searchUri(): String? {
        val s = _state.value
        val q = s.searchQuery?.trim().orEmpty()
        if (q.isEmpty()) return null
        val base = s.searchScope ?: CrUri.MY_PREFIX
        val encoded = java.net.URLEncoder.encode(q, "UTF-8").replace("+", "%20")
        return buildString {
            append(base).append("?name=").append(encoded).append("&case_folding")
            s.searchType?.filter?.let { append('&').append(it) }
        }
    }

    private fun runSearch(debounceMs: Long = 0) {
        searchJob?.cancel()
        val uri = searchUri()
        if (uri == null) {
            _state.value = _state.value.copy(searchResults = emptyList(), searchNextToken = null, searchLoading = false, searchLoadingMore = false, searchError = null)
            return
        }
        _state.value = _state.value.copy(searchLoading = true, searchError = null, searchLoadingMore = false)
        searchJob = viewModelScope.launch {
            if (debounceMs > 0) kotlinx.coroutines.delay(debounceMs)
            try {
                val res = repo().list(uri, orderBy = "updated_at", orderDirection = "desc")
                _state.value = _state.value.copy(
                    searchLoading = false,
                    searchResults = res.files,
                    searchNextToken = res.pagination.nextToken,
                )
                prefetchThumbs(res.files)
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (!handleSessionExpiry(e)) _state.value = _state.value.copy(searchLoading = false, searchError = e.message)
            }
        }
    }

    fun searchMore() {
        val s = _state.value
        val token = s.searchNextToken ?: return
        val uri = searchUri() ?: return
        if (s.searchLoadingMore || s.searchLoading) return
        _state.value = s.copy(searchLoadingMore = true)
        viewModelScope.launch {
            try {
                val res = repo().list(uri, pageToken = token, orderBy = "updated_at", orderDirection = "desc")
                if (searchUri() != uri) return@launch
                _state.value = _state.value.copy(
                    searchLoadingMore = false,
                    searchResults = _state.value.searchResults + res.files,
                    searchNextToken = res.pagination.nextToken,
                )
            } catch (e: Exception) {
                if (searchUri() == uri) {
                    _state.value = _state.value.copy(searchLoadingMore = false, snackbar = (e.message).toMessage())
                }
            }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _state.value = _state.value.copy(
            searchQuery = null,
            searchScope = null,
            searchType = null,
            searchResults = emptyList(),
            searchNextToken = null,
            searchLoading = false,
            searchLoadingMore = false,
            searchError = null,
        )
    }

    // ---- file operations --------------------------------------------------

    fun mkdir(name: String) = mkdirIn(_state.value.currentUri, name)

    fun mkdirIn(parent: String, name: String) {
        if (name.isBlank()) return
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            runCatching { repo().mkdir(CrUri.join(parent, name)) }
                .onSuccess {
                    listingCache.remove("$accountId|$parent")
                    if (parent == _state.value.currentUri) refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun setFolderColor(file: FileObject, color: String?) {
        if (!file.isFolder || !file.path.startsWith("${CrUri.MY_PREFIX}/")) return
        val accountId = _state.value.activeAccountId
        val repository = repo()
        viewModelScope.launch {
            try {
                repository.setFolderColor(file.path, color)
                val parent = CrUri.parent(file.path)
                listingCache.remove("$accountId|$parent")
                val current = _state.value
                if (current.activeAccountId == accountId) {
                    if (current.searchQuery != null) runSearch()
                    if (current.currentUri == parent && !current.selecting) refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.activeAccountId == accountId && !handleSessionExpiry(e)) {
                    _state.value = _state.value.copy(snackbar = (e.message ?: "Could not change folder color").toMessage())
                }
            }
        }
    }

    fun rename(file: FileObject, newName: String) {
        if (newName.isBlank() || newName == file.name) return
        viewModelScope.launch {
            runCatching { repo().rename(file.path, newName) }
                .onSuccess { refresh() }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun delete(file: FileObject) = deletePaths(listOf(file.path))

    private fun deletePaths(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo().delete(paths) }
                .onSuccess {
                    val n = paths.size
                    _state.value = _state.value.copy(
                        snackbar = UiMessage(
                            text = if (n == 1) "${CrUri.fileName(paths[0])} moved to trash" else "$n items moved to trash",
                            actionLabel = "Undo",
                            action = { undoDelete(paths) },
                        ),
                    )
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    private fun undoDelete(originalPaths: List<String>) {
        viewModelScope.launch {
            runCatching {
                val wanted = originalPaths.toSet()
                val trashed = mutableListOf<String>()
                var token: String? = null
                var pages = 0
                do {
                    val page = repo().list(
                        Category.TRASH.uri,
                        pageToken = token,
                        orderBy = "updated_at",
                        orderDirection = "desc",
                        pageSize = 200,
                    )
                    trashed += page.files.filter { it.restoreUri in wanted }.map { it.path }
                    token = page.pagination.nextToken
                    pages++
                } while (trashed.size < wanted.size && !token.isNullOrEmpty() && pages < UNDO_MAX_PAGES)
                if (trashed.isEmpty()) error("Couldn't find the items in the trash")
                repo().restore(trashed)
            }
                .onSuccess {
                    listingCache.clear()
                    _state.value = _state.value.copy(snackbar = UiMessage("Restored"))
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun toggleFavorite(context: Context, file: FileObject) {
        if (file.isFolder) return
        val accountId = _state.value.activeAccountId
        val existing = _state.value.favorites.firstOrNull { CrUri.canonical(it.path) == CrUri.canonical(file.path) }
        if (existing != null) {
            removeFavorite(existing)
            return
        }
        DownloadWorker.enqueueKeepOffline(
            context = context,
            accountId = accountId,
            path = file.path,
            fileId = file.id,
            name = file.name,
            size = file.size,
            updatedAt = file.updatedAt,
        )
        _state.value = _state.value.copy(snackbar = UiMessage("Saving ${file.name} offline"))
    }

    fun refreshFavorite(context: Context, entry: FavoriteEntry) {
        DownloadWorker.enqueueKeepOffline(
            context = context,
            accountId = entry.accountId,
            path = entry.path,
            fileId = "",
            name = entry.name,
            size = entry.size,
            updatedAt = entry.remoteUpdatedAt,
            replaceExisting = true,
        )
    }

    fun removeFavorite(entry: FavoriteEntry) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { File(entry.localFile).delete() }
            favorites.remove(entry.path, entry.accountId)
        }
    }

    fun removeDownloadRecord(context: Context, entry: DownloadedEntry, deleteFile: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            if (deleteFile) {
                if (entry.localPath.isNotBlank()) runCatching { File(entry.localPath).delete() }
                if (entry.contentUri.isNotBlank()) {
                    runCatching { context.contentResolver.delete(android.net.Uri.parse(entry.contentUri), null, null) }
                }
            }
            downloadStore?.remove(entry.accountId, entry.path)
        }
    }

    suspend fun shareLink(
        file: FileObject,
        password: String = "",
        expireSeconds: Int = 0,
        downloads: Int = 0,
    ): String = repo().createShare(uri = file.path, password = password, expireSeconds = expireSeconds, downloads = downloads)

    // ---- Slice 2: editor, versions, archives, workflows, shares, trash ----

    suspend fun saveFileContent(context: Context, file: FileObject, content: String): FileObject? {
        val accountId = _state.value.activeAccountId
        val updated = repo().saveFileContent(file.path, content, file.primaryEntity)
        val dest = persistentFileFor(context, accountId, file)
        withContext(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            dest.writeText(content, Charsets.UTF_8)
        }
        val newSize = dest.length()
        val newUpdatedAt = updated?.updatedAt?.takeIf { it.isNotBlank() } ?: file.updatedAt
        downloadStore?.put(
            DownloadedEntry(
                accountId = accountId,
                path = file.path,
                fileId = updated?.id?.ifBlank { file.id } ?: file.id,
                name = file.name,
                size = newSize,
                remoteUpdatedAt = newUpdatedAt,
                localPath = dest.absolutePath,
                mimeType = URLConnection.guessContentTypeFromName(file.name) ?: "text/plain",
                downloadedAt = System.currentTimeMillis(),
                isArchive = false,
            ),
        )
        val merged = (updated ?: file).copy(
            size = newSize,
            updatedAt = newUpdatedAt,
            primaryEntity = updated?.primaryEntity?.ifBlank { file.primaryEntity } ?: file.primaryEntity,
        )
        _state.value = _state.value.copy(
            files = _state.value.files.map { if (it.path == file.path) merged else it },
        )
        listingCache.remove("$accountId|${CrUri.parent(file.path)}")
        return updated
    }

    fun createEmptyFile(name: String, onCreated: (FileObject?) -> Unit) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val accountId = _state.value.activeAccountId
        val parent = _state.value.currentUri
        val uri = CrUri.join(parent, clean)
        viewModelScope.launch {
            runCatching { repo().createEmptyFile(uri) }
                .onSuccess { created ->
                    listingCache.remove("$accountId|$parent")
                    refresh()
                    onCreated(created ?: FileObject(id = uri, name = clean, path = uri, type = 0, size = 0L))
                }
                .onFailure {
                    _state.value = _state.value.copy(snackbar = (it.message ?: "Couldn't create file").toMessage())
                    onCreated(null)
                }
        }
    }

    suspend fun listArchive(uri: String): List<ArchivedEntry> = repo().listArchive(uri).files

    suspend fun fileInfoExtended(uri: String): FileObject = repo().fileInfoExtended(uri)

    suspend fun setCurrentVersion(uri: String, version: String) {
        repo().setCurrentVersion(uri, version)
        listingCache.remove("${_state.value.activeAccountId}|${CrUri.parent(uri)}")
        refresh()
    }

    suspend fun deleteVersion(uri: String, version: String) {
        repo().deleteVersion(uri, version)
    }

    fun createArchiveTask(src: List<String>, dst: String) {
        if (src.isEmpty() || dst.isBlank()) return
        viewModelScope.launch {
            runCatching { repo().createArchiveTask(src, dst) }
                .onSuccess {
                    _state.value = _state.value.copy(snackbar = UiMessage("Compression queued"))
                    loadServerTasks()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Archive failed").toMessage()) }
        }
    }

    fun createExtractTask(src: String, dst: String, password: String = "") {
        if (src.isBlank() || dst.isBlank()) return
        viewModelScope.launch {
            runCatching { repo().createExtractTask(src, dst, password = password) }
                .onSuccess {
                    _state.value = _state.value.copy(snackbar = UiMessage("Extraction queued"))
                    loadServerTasks()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Extract failed").toMessage()) }
        }
    }

    fun createRemoteDownload(urls: List<String>, dst: String, fileName: String = "") {
        val cleanUrls = urls.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanUrls.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo().createRemoteDownload(cleanUrls, dst, fileName) }
                .onSuccess {
                    _state.value = _state.value.copy(snackbar = UiMessage("Remote download queued"))
                    loadServerTasks()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Remote download failed").toMessage()) }
        }
    }

    fun loadServerTasks() {
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            _state.value = _state.value.copy(serverTasksLoading = true)
            runCatching { repo().listTasks(category = "general", pageSize = 40) }
                .onSuccess { res ->
                    if (_state.value.activeAccountId == accountId) {
                        _state.value = _state.value.copy(serverTasks = res.tasks, serverTasksLoading = false)
                    } else {
                        _state.value = _state.value.copy(serverTasksLoading = false)
                    }
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(serverTasksLoading = false)
                    handleSessionExpiry(e as? Exception ?: Exception(e))
                }
        }
    }

    fun retryServerTask(id: String) {
        viewModelScope.launch {
            runCatching { repo().retryTask(id) }
                .onSuccess {
                    _state.value = _state.value.copy(snackbar = UiMessage("Task queued for retry"))
                    loadServerTasks()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Retry failed").toMessage()) }
        }
    }

    fun cancelServerTask(id: String) {
        viewModelScope.launch {
            runCatching { repo().cancelTask(id) }
                .onSuccess {
                    _state.value = _state.value.copy(snackbar = UiMessage("Task cancelled"))
                    loadServerTasks()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Cancel failed").toMessage()) }
        }
    }

    fun deleteServerTask(id: String) {
        viewModelScope.launch {
            runCatching { repo().deleteTask(id) }
                .onSuccess {
                    _state.value = _state.value.copy(serverTasks = _state.value.serverTasks.filterNot { it.id == id })
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Delete failed").toMessage()) }
        }
    }

    fun loadShares() {
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            _state.value = _state.value.copy(sharesLoading = true, sharesError = null)
            runCatching { repo().listShares(pageSize = 100) }
                .onSuccess { res ->
                    if (_state.value.activeAccountId == accountId) {
                        _state.value = _state.value.copy(shares = res.shares, sharesLoading = false)
                    } else {
                        _state.value = _state.value.copy(sharesLoading = false)
                    }
                }
                .onFailure { e ->
                    if (!handleSessionExpiry(e as? Exception ?: Exception(e))) {
                        _state.value = _state.value.copy(sharesLoading = false, sharesError = e.message)
                    }
                }
        }
    }

    suspend fun createShare(file: FileObject, params: ShareFormParams): String {
        val url = repo().createShare(
            uri = file.path,
            password = params.password,
            expireSeconds = params.expireSeconds,
            downloads = params.downloads,
            allowUpload = params.allowUpload,
            allowEdit = params.allowEdit,
            previewOnly = params.previewOnly,
            uploadOnly = params.uploadOnly,
            showReadme = params.showReadme,
            note = params.note,
            listedPublicly = params.listedPublicly,
            slug = params.slug,
        )
        loadShares()
        return url
    }

    suspend fun editShare(share: ShareItem, params: ShareFormParams): String {
        val uri = share.sourceUri.ifBlank { CrUri.join(CrUri.MY_PREFIX, share.name) }
        val url = repo().editShare(
            id = share.id,
            uri = uri,
            password = params.password,
            expireSeconds = params.expireSeconds,
            downloads = params.downloads,
            allowUpload = params.allowUpload,
            allowEdit = params.allowEdit,
            previewOnly = params.previewOnly,
            uploadOnly = params.uploadOnly,
            showReadme = params.showReadme,
            note = params.note,
            listedPublicly = params.listedPublicly,
            slug = params.slug,
        )
        loadShares()
        return url
    }

    fun deleteShare(share: ShareItem) {
        viewModelScope.launch {
            runCatching { repo().deleteShare(share.id) }
                .onSuccess {
                    _state.value = _state.value.copy(
                        shares = _state.value.shares.filterNot { it.id == share.id },
                        snackbar = UiMessage("Share revoked"),
                    )
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Revoke failed").toMessage()) }
        }
    }

    fun emptyTrash() {
        val accountId = _state.value.activeAccountId
        viewModelScope.launch {
            runCatching { repo().emptyTrash() }
                .onSuccess {
                    listingCache.remove("$accountId|${Category.TRASH.uri}")
                    _state.value = _state.value.copy(snackbar = UiMessage("Trash emptied"))
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = (it.message ?: "Couldn't empty trash").toMessage()) }
        }
    }

    fun restore(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo().restore(paths) }
                .onSuccess {
                    listingCache.clear()
                    _state.value = _state.value.copy(
                        selected = emptySet(),
                        snackbar = ("Restored ${paths.size} item${if (paths.size == 1) "" else "s"}").toMessage(),
                    )
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun deleteForever(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo().delete(paths, permanently = true) }
                .onSuccess {
                    _state.value = _state.value.copy(
                        selected = emptySet(),
                        snackbar = ("Deleted ${paths.size} item${if (paths.size == 1) "" else "s"} permanently").toMessage(),
                    )
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    private fun prefetchThumbs(files: List<FileObject>) {
        val accountId = _state.value.activeAccountId
        val wanted = files.filter {
            val key = "$accountId|${it.id}"
            it.mayHaveThumbnail && !thumbCache.containsKey(key) && key !in noThumb
        }.take(PREFETCH_THUMBS)
        if (wanted.isEmpty()) return
        viewModelScope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(PREFETCH_PARALLELISM)
            wanted.forEach { f ->
                launch { gate.withPermit { runCatching { thumbUrl(f) } } }
            }
        }
    }

    suspend fun thumbUrl(file: FileObject): String? {
        val key = "${_state.value.activeAccountId}|${file.id}"
        if (!file.mayHaveThumbnail || key in noThumb) return null
        thumbCache[key]?.let { (url, fetchedAt) ->
            if (System.currentTimeMillis() - fetchedAt < THUMB_TTL_MS) return url
        }
        val url = repo().thumbUrl(file.path)
        if (url == null) noThumb.add(key)
        else thumbCache[key] = url to System.currentTimeMillis()
        return url
    }

    fun consumeSnackbar() {
        _state.value = _state.value.copy(snackbar = null)
    }

    private fun String?.toMessage(): UiMessage? = this?.let { UiMessage(it) }

    private fun sortFiles(files: List<FileObject>, sort: SortOrder = _state.value.view.sort): List<FileObject> {
        val byType = compareByDescending<FileObject> { it.isFolder }
        if (sort.by != SortBy.NAME) return files.sortedWith(byType)
        val byName = compareBy<FileObject, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        return files.sortedWith(byType.then(if (sort.ascending) byName else byName.reversed()))
    }
}
