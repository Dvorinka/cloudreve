package org.cloudreve.android.ui.files

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import org.cloudreve.android.api.CapacityResponse
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.ApiException
import org.cloudreve.android.data.BackupStats
import org.cloudreve.android.data.CameraUploadSettings
import org.cloudreve.android.data.SessionManager
import org.cloudreve.android.data.SyncFolderSettings
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.data.FavoriteEntry
import org.cloudreve.android.data.FavoritesStore
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.data.SortBy
import org.cloudreve.android.data.SortOrder
import org.cloudreve.android.data.ViewMode
import org.cloudreve.android.data.ViewPrefs
import org.cloudreve.android.data.ViewSettings
import org.cloudreve.android.util.CrUri
import org.cloudreve.android.work.BackgroundSync
import org.cloudreve.android.work.CameraUploadWorker
import org.cloudreve.android.work.SyncFolderWorker
import org.cloudreve.android.work.UploadStatus
import org.cloudreve.android.work.UploadWorker
import java.io.File
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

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

/** Signed thumbnail URLs are refetched after this; servers typically sign for ~1 h. */
internal const val THUMB_TTL_MS = 50L * 60 * 1000

/** One-off message for the snackbar, optionally with an action such as Undo. */
data class UiMessage(val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

data class FilesUiState(
    /** Landing page with Recent and Categories; false while browsing a folder or category. */
    val home: Boolean = true,
    val recent: List<FileObject> = emptyList(),
    val recentLoading: Boolean = false,
    val currentUri: String = CrUri.MY_PREFIX,
    val files: List<FileObject> = emptyList(),
    /** No usable listing yet: show a spinner instead of files. */
    val loading: Boolean = false,
    /** A cached listing is on screen while a fresh one is fetched. */
    val revalidating: Boolean = false,
    val loadingMore: Boolean = false,
    val nextToken: String? = null,
    val error: String? = null,
    val snackbar: UiMessage? = null,
    val view: ViewPrefs = ViewPrefs(),
    /** Paths of files picked in selection mode; empty means not selecting. */
    val selected: Set<String> = emptySet(),
    /** Upload batches still running, newest last. */
    val uploads: List<UploadStatus> = emptyList(),
    /** Periodic camera backup / folder mirror runs in progress. */
    val backgroundSyncs: List<BackgroundSync.Status> = emptyList(),
    /** Photo backup standing; null while off, unpermitted or not yet computed. */
    val backupStats: BackupStats.Stats? = null,
    /** Rejected or missing photo backup items shown in the Sync & Activity center. */
    val backupIssues: List<BackupLedger.Item> = emptyList(),
    /** Account storage capacity for the Home storage card. */
    val capacity: CapacityResponse? = null,
    /** Connected server host (for subtle display on Home and Sync & Activity). */
    val serverHost: String = "",
    /** Current SAF folder sync settings snapshot. */
    val syncFolder: SyncFolderSettings.Snapshot? = null,
    /** Files being fetched for open/download: path to fraction (null = size unknown). */
    val downloading: Map<String, Float?> = emptyMap(),
    /** Non-null while the search UI is open (even with an empty query). */
    val searchQuery: String? = null,
    /** Folder the search is limited to; null = whole drive. */
    val searchScope: String? = null,
    val searchType: Category? = null,
    val searchResults: List<FileObject> = emptyList(),
    val searchNextToken: String? = null,
    val searchLoading: Boolean = false,
    val searchLoadingMore: Boolean = false,
    val searchError: String? = null,
    val favorites: List<FavoriteEntry> = emptyList(),
    /** File a deep link resolved to; the screen opens it once and clears. */
    val pendingOpen: FileObject? = null,
) {
    val favoritePaths: Set<String> get() = favorites.map { it.path }.toSet()
    val selecting: Boolean get() = selected.isNotEmpty()
    /** Uploads landing in the folder on screen; shown inline above the files. */
    val uploadsHere: List<UploadStatus> get() = uploads.filter { it.parentUri == currentUri }
    val category: Category? get() = Category.fromUri(currentUri)
    /** Category listings mix folders; the row subtitle names each file's folder. */
    val virtual: Boolean get() = category != null
    val inTrash: Boolean get() = category == Category.TRASH
    val backupRunning: Boolean get() = backgroundSyncs.any { it.kind == BackgroundSync.Kind.CAMERA }

    /**
     * "24 items" for the top bar; "50+ items" while more pages remain, since
     * the cursor-paginated API gives no total. Null while nothing is loaded.
     */
    val itemCountLabel: String?
        get() {
            if (loading && files.isEmpty()) return null
            val n = files.size
            if (n == 0 && nextToken == null) return null
            val more = if (nextToken != null) "+" else ""
            return "${"%,d".format(n)}$more item${if (n == 1 && more.isEmpty()) "" else "s"}"
        }
    /** Effective display mode: galleries keep their own preference. */
    val effectiveMode: ViewMode get() = if (category?.gallery == true) view.galleryMode else view.mode
    val folderName: String
        get() {
            return category?.label ?: CrUri.displayName(currentUri)
        }
}

class FilesViewModel(
    private val repo: FileRepository,
    private val favorites: FavoritesStore,
    private val viewSettings: ViewSettings,
    private val workManager: WorkManager,
    private val backupStats: BackupStats,
    private val cameraSettings: CameraUploadSettings,
    private val backupLedger: BackupLedger,
    private val syncFolderSettings: SyncFolderSettings? = null,
    private val sessionManager: SessionManager? = null,
    /** Invoked when the server no longer accepts our session; the caller returns to login. */
    private val onSessionExpired: suspend () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(FilesUiState())
    val state: StateFlow<FilesUiState> = _state

    /** Resolved thumbnail URLs by file id with fetch time, shared across list/grid recompositions. */
    private val thumbCache = ConcurrentHashMap<String, Pair<String, Long>>()
    private val noThumb = ConcurrentHashMap.newKeySet<String>()
    /** Last progress emission per path; download callbacks fire every 256 KB. */
    private val lastProgressAt = ConcurrentHashMap<String, Long>()

    private companion object {
        const val RECENT_COUNT = 12
        const val PREFETCH_THUMBS = 40
        const val PREFETCH_PARALLELISM = 6
        const val PROGRESS_INTERVAL_MS = 200L
        const val UNDO_MAX_PAGES = 10
    }

    private val downloadJobs = ConcurrentHashMap<String, Job>()
    /** Finished upload ids already reported, so a replayed WorkInfo is not announced twice. */
    private val announcedUploads = HashSet<java.util.UUID>()

    init {
        loadRecent()
        loadBackupStats()
        loadCapacity()
        observeUploads()
        // Settings toggles (enable, include videos, folder) change the numbers.
        viewModelScope.launch { cameraSettings.snapshot.collect { loadBackupStats() } }
        syncFolderSettings?.let { settings ->
            viewModelScope.launch {
                settings.snapshot.collect { snap ->
                    _state.value = _state.value.copy(syncFolder = snap)
                }
            }
        }
        sessionManager?.let { session ->
            viewModelScope.launch {
                session.serverUrl.collect { url ->
                    val host = runCatching { java.net.URI(url).host }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: url.removePrefix("https://").removePrefix("http://").trimEnd('/')
                    _state.value = _state.value.copy(serverHost = host)
                }
            }
        }
        viewModelScope.launch {
            favorites.entries.collect { list ->
                _state.value = _state.value.copy(favorites = list)
            }
        }
        viewModelScope.launch {
            var first = true
            viewSettings.prefs.collect { prefs ->
                val sortChanged = prefs.sort != _state.value.view.sort
                _state.value = _state.value.copy(view = prefs)
                // Sorting is done server-side, so a new order means a new listing.
                if (!first && sortChanged) refresh()
                first = false
            }
        }
    }

    /** Last good listing per folder, so going back (or returning) paints instantly. */
    private val listingCache = HashMap<String, Listing>()
    private data class Listing(val files: List<FileObject>, val nextToken: String?, val sortKey: SortOrder)

    fun refresh() {
        val uri = _state.value.currentUri
        val cached = listingCache[uri]?.takeIf { it.sortKey == _state.value.view.sort }
        _state.value = _state.value.copy(
            loading = cached == null,
            revalidating = cached != null,
            error = null,
            files = cached?.files ?: emptyList(),
            nextToken = cached?.nextToken,
            selected = emptySet(),
            loadingMore = false,
        )
        viewModelScope.launch {
            try {
                val res = list(uri)
                // The user may have moved on while this was in flight.
                if (_state.value.currentUri != uri) return@launch
                val files = sortFiles(res.files)
                listingCache[uri] = Listing(files, res.pagination.nextToken, _state.value.view.sort)
                _state.value = _state.value.copy(
                    loading = false,
                    revalidating = false,
                    files = files,
                    nextToken = res.pagination.nextToken,
                )
                prefetchThumbs(files)
            } catch (e: Exception) {
                if (_state.value.currentUri != uri) return@launch
                if (!handleSessionExpiry(e)) {
                    // Keep showing the cached files if we had them; only surface the error otherwise.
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
        if (s.loadingMore) return
        _state.value = s.copy(loadingMore = true)
        viewModelScope.launch {
            try {
                val res = list(uri, token)
                // The user may have navigated away; the page belongs to the old folder.
                if (_state.value.currentUri != uri) return@launch
                val files = sortFiles(_state.value.files + res.files)
                listingCache[uri] = Listing(files, res.pagination.nextToken, _state.value.view.sort)
                _state.value = _state.value.copy(
                    loadingMore = false,
                    files = files,
                    nextToken = res.pagination.nextToken,
                )
            } catch (e: Exception) {
                if (_state.value.currentUri == uri) {
                    _state.value = _state.value.copy(loadingMore = false, snackbar = (e.message).toMessage())
                }
            }
        }
    }

    private suspend fun list(uri: String, token: String? = null) =
        if (Category.fromUri(uri) != null) {
            // Categories read like a timeline, as in the Files app.
            repo.list(uri, pageToken = token, orderBy = "updated_at", orderDirection = "desc")
        } else {
            repo.list(
                uri,
                pageToken = token,
                orderBy = _state.value.view.sort.by.apiName,
                orderDirection = _state.value.view.sort.apiDirection,
            )
        }

    /** True (and session torn down) when the error means we must log in again. */
    private suspend fun handleSessionExpiry(e: Exception): Boolean {
        if (e is ApiException && e.code == ApiException.CODE_LOGIN_REQUIRED) {
            onSessionExpired()
            return true
        }
        return false
    }

    fun navigateTo(file: FileObject) {
        if (!file.isFolder) return
        _state.value = _state.value.copy(currentUri = file.path, home = false)
        refresh()
    }

    /** Up one folder; from the root folder or a category back to the home page. */
    fun navigateUp(): Boolean {
        val s = _state.value
        if (s.home) return false
        if (CrUri.isRoot(s.currentUri) || s.virtual) {
            goHome()
            return true
        }
        _state.value = s.copy(currentUri = CrUri.parent(s.currentUri))
        refresh()
        return true
    }

    fun goHome() {
        _state.value = _state.value.copy(home = true, currentUri = CrUri.MY_PREFIX, selected = emptySet())
        loadRecent()
        loadBackupStats()
        loadCapacity()
    }

    /**
     * `cloudreve://` link tapped outside the app. `my/...` names a file or
     * folder; stat answers which (folders list, files open in the viewer),
     * `trash` opens the Trash category. A dead link lands on the folder's
     * usual error listing.
     */
    fun openDeepLink(raw: String) {
        val uri = raw.trimEnd('/')
        if (uri == Category.TRASH.uri) {
            openCategory(Category.TRASH)
            return
        }
        if (!uri.startsWith(CrUri.MY_PREFIX)) return
        viewModelScope.launch {
            val file = runCatching { repo.stat(uri) }.getOrNull()
            if (file != null) {
                _state.value = _state.value.copy(
                    home = false, currentUri = CrUri.parent(uri), pendingOpen = file,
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

    /** Jump straight to a folder by URI (used by the backup card). */
    fun openFolder(uri: String) {
        _state.value = _state.value.copy(home = false, currentUri = uri)
        refresh()
    }

    fun openMyFiles() {
        _state.value = _state.value.copy(home = false, currentUri = CrUri.MY_PREFIX)
        refresh()
    }

    fun openCategory(category: Category) {
        _state.value = _state.value.copy(home = false, currentUri = category.uri)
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
        viewModelScope.launch {
            val cap = runCatching { repo.capacity() }.getOrNull()
            if (cap != null) _state.value = _state.value.copy(capacity = cap)
        }
    }

    /** Retries a single rejected or missing photo backup entry. */
    fun retryBackupItem(context: Context, sha256: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { backupLedger.forgetByHash(sha256) }
            kickBackup(context)
            loadBackupStats()
            _state.value = _state.value.copy(snackbar = UiMessage("Queued photo for retry"))
        }
    }

    /** Triggers an immediate run of folder sync when configured and enabled. */
    fun syncFolderNow(context: Context) {
        val snap = _state.value.syncFolder ?: return
        if (!snap.enabled || snap.treeUri == null) return
        SyncFolderWorker.syncNow(context, snap.wifiOnly)
        _state.value = _state.value.copy(snackbar = UiMessage("Folder sync queued"))
    }

    /** Triggers camera backup and folder sync if either is enabled. */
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
            loadCapacity()
            loadBackupStats()
            _state.value = _state.value.copy(
                snackbar = UiMessage(
                    if (kicked > 0) "Sync started" else "Storage status refreshed"
                )
            )
        }
    }

    /** Refreshes every offline favorite sequentially without dropping existing copies on failure. */
    fun refreshAllFavorites(context: Context) {
        val entries = _state.value.favorites
        if (entries.isEmpty()) return
        viewModelScope.launch {
            var ok = 0
            var fail = 0
            for (entry in entries) {
                runCatching {
                    val url = repo.downloadUrl(entry.path)
                    repo.downloadToFile(url, File(entry.localFile)) { _, _ -> }
                    favorites.put(entry.copy(savedAt = System.currentTimeMillis()))
                }.onSuccess { ok++ }.onFailure { fail++ }
            }
            _state.value = _state.value.copy(
                snackbar = UiMessage(
                    if (fail == 0) "Updated $ok offline file${if (ok == 1) "" else "s"}"
                    else "Updated $ok, $fail failed"
                )
            )
        }
    }

    /** Photos the server refused, or that went missing from it, become pending again. */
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

    /** A manual run while paused is the user's resume gesture. */
    private suspend fun kickBackup(context: Context) {
        val snap = cameraSettings.snapshotNow()
        if (snap.paused) CameraUploadWorker.resume(context)
        else CameraUploadWorker.syncNow(context, snap.wifiOnly)
    }

    /** Newest files across the drive for the home page's Recent strip. */
    fun loadRecent() {
        if (_state.value.recentLoading) return
        _state.value = _state.value.copy(recentLoading = true)
        viewModelScope.launch {
            runCatching {
                repo.list(Category.RECENT.uri, orderBy = "updated_at", orderDirection = "desc", pageSize = RECENT_COUNT)
            }.onSuccess { res ->
                _state.value = _state.value.copy(recent = res.files.filter { !it.isFolder }, recentLoading = false)
            }.onFailure { e ->
                _state.value = _state.value.copy(recentLoading = false)
                if (!handleSessionExpiry(e as? Exception ?: Exception(e))) {
                    _state.value = _state.value.copy(snackbar = (e.message).toMessage())
                }
            }
        }
    }

    // ---- transfers --------------------------------------------------------

    private fun observeUploads() {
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
    }

    private fun announceUpload(u: UploadStatus) {
        val message = when {
            u.state == WorkInfo.State.CANCELLED -> "Upload cancelled"
            u.failed == 0 -> "Uploaded ${u.uploaded} file${if (u.uploaded == 1) "" else "s"}"
            u.uploaded == 0 -> "Upload failed" + (u.error?.let { ": $it" } ?: "")
            else -> "Uploaded ${u.uploaded}, ${u.failed} failed"
        }
        _state.value = _state.value.copy(snackbar = (message).toMessage())
        if (u.uploaded > 0) {
            if (_state.value.home) loadRecent() else if (u.parentUri == _state.value.currentUri) refresh()
        }
    }

    fun cancelUpload(id: java.util.UUID) {
        workManager.cancelWorkById(id)
    }

    /**
     * Fetches [file] into the app cache, reusing a previous copy when the size
     * still matches, and reports progress in [FilesUiState.downloading]. A
     * second call for a file already in flight cancels that download.
     */
    fun fetchForOpen(context: Context, file: FileObject, onReady: (File) -> Unit) {
        downloadJobs.remove(file.path)?.let {
            it.cancel()
            return
        }
        val dest = cacheFileFor(context, file)
        if (dest.exists() && dest.length() == file.size) {
            onReady(dest)
            return
        }
        setDownloading(file.path, null)
        val job = viewModelScope.launch {
            try {
                val url = repo.downloadUrl(file.path)
                repo.downloadToFile(url, dest) { done, total ->
                    setDownloading(file.path, if (total > 0) done.toFloat() / total else null)
                }
                onReady(dest)
            } catch (_: CancellationException) {
                // user cancelled; nothing to say
            } catch (e: Exception) {
                _state.value = _state.value.copy(snackbar = (e.message ?: "Download failed").toMessage())
            } finally {
                downloadJobs.remove(file.path)
                clearDownloading(file.path)
            }
        }
        downloadJobs[file.path] = job
    }

    private fun setDownloading(path: String, fraction: Float?) {
        // Progress callbacks arrive every 256 KB; emitting each one recomposes
        // the whole file list. Throttle to ~5 updates a second; null (start)
        // and 1.0 (done) always pass through.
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

    private fun cacheFileFor(context: Context, file: FileObject): File =
        File(File(context.cacheDir, "downloads"), file.id).resolve(file.name)

    /**
     * Downloads [file] somewhere the user can actually find it: the MediaStore
     * Downloads collection on API 29+, the app's external files dir below that.
     * Folders come down as a server-built zip named "<folder>.zip". Progress
     * shows in [FilesUiState.downloading]; the snackbar reports the saved name.
     */
    fun saveToDevice(context: Context, file: FileObject) {
        val key = "save:${file.path}"
        downloadJobs.remove(key)?.cancel()
        setDownloading(file.path, null)
        val job = viewModelScope.launch {
            try {
                val savedName = withContext(Dispatchers.IO) { saveToDeviceIo(context, file) }
                _state.value = _state.value.copy(snackbar = UiMessage("Saved $savedName"))
            } catch (_: CancellationException) {
                // user cancelled; nothing to say
            } catch (e: Exception) {
                _state.value = _state.value.copy(snackbar = (e.message ?: "Download failed").toMessage())
            } finally {
                downloadJobs.remove(key)
                clearDownloading(file.path)
            }
        }
        downloadJobs[key] = job
    }

    private suspend fun saveToDeviceIo(context: Context, file: FileObject): String {
        val archive = file.isFolder
        val url = repo.downloadUrl(file.path, archive = archive)
        val displayName = if (archive) "${file.name}.zip" else file.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(
                    MediaStore.Downloads.MIME_TYPE,
                    if (archive) "application/zip"
                    else java.net.URLConnection.guessContentTypeFromName(displayName)
                        ?: "application/octet-stream",
                )
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Cloudreve")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw ApiException(-1, "Could not create download")
            try {
                resolver.openOutputStream(uri)!!.use { out -> streamTo(url, out, file.path) }
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null, null,
            )
            return displayName
        }
        // API 28: no MediaStore Downloads collection; the app-specific external
        // dir needs no permission and survives cache eviction.
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        var dest = File(dir, displayName)
        var n = 1
        while (dest.exists()) {
            dest = File(dir, "${file.name} ($n)${if (archive) ".zip" else ""}")
            n++
        }
        repo.downloadToFile(url, dest) { done, total ->
            setDownloading(file.path, if (total > 0) done.toFloat() / total else null)
        }
        return dest.name
    }

    /** Streams a download [url] into [out] with throttled progress for [path]. */
    private suspend fun streamTo(url: String, out: OutputStream, path: String) {
        val resp = repo.download(url)
        if (!resp.isSuccessful) throw ApiException(resp.code(), "Download failed: HTTP ${resp.code()}")
        val body = resp.body() ?: throw ApiException(-1, "Empty download")
        val total = body.contentLength()
        var done = 0L
        val buffer = ByteArray(256 * 1024)
        body.byteStream().use { input ->
            out.use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    done += read
                    setDownloading(path, if (total > 0) done.toFloat() / total else null)
                }
            }
        }
    }

    /** Signed inline URL for streaming a preview (image, video, audio). */
    suspend fun previewUrl(file: FileObject): String = repo.contentUrl(file.path)

    /** Local copy for renderers that need a file (PDF, text); downloads if missing. */
    suspend fun localCopy(context: Context, file: FileObject, onProgress: (Float?) -> Unit): File {
        val dest = cacheFileFor(context, file)
        if (dest.exists() && dest.length() == file.size) return dest
        val url = repo.downloadUrl(file.path)
        repo.downloadToFile(url, dest) { done, total -> onProgress(if (total > 0) done.toFloat() / total else null) }
        return dest
    }

    /** Files of the folder on screen that open in the in-app viewer, in list order. */
    fun previewableSiblings(file: FileObject): List<FileObject> {
        val kind = FileKind.of(file)
        val gallery = kind == FileKind.IMAGE || kind == FileKind.VIDEO
        return _state.value.files.filter {
            !it.isFolder && if (gallery) FileKind.of(it).let { k -> k == FileKind.IMAGE || k == FileKind.VIDEO } else FileKind.of(it) == kind
        }.ifEmpty { listOf(file) }
    }

    // ---- view preferences -------------------------------------------------

    fun toggleViewMode() {
        val s = _state.value
        val next = if (s.effectiveMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST
        viewModelScope.launch {
            if (s.category?.gallery == true) viewSettings.setGalleryMode(next) else viewSettings.setMode(next)
        }
    }

    /** Picking the active key again flips the direction, like the Files app. */
    fun sortBy(by: SortBy) {
        val cur = _state.value.view.sort
        val next = if (cur.by == by) cur.copy(ascending = !cur.ascending)
        else SortOrder(by, ascending = by == SortBy.NAME)
        viewModelScope.launch { viewSettings.setSort(next) }
    }

    // ---- selection --------------------------------------------------------

    fun toggleSelected(file: FileObject) {
        val cur = _state.value.selected
        _state.value = _state.value.copy(
            selected = if (file.path in cur) cur - file.path else cur + file.path,
        )
    }

    /** Select or clear a whole date group from its header control. */
    fun toggleGroup(files: List<FileObject>) {
        val paths = files.map { it.path }
        val cur = _state.value.selected
        _state.value = _state.value.copy(selected = if (paths.all { it in cur }) cur - paths.toSet() else cur + paths)
    }

    fun selectAll() {
        _state.value = _state.value.copy(selected = _state.value.files.map { it.path }.toSet())
    }

    fun clearSelection() {
        _state.value = _state.value.copy(selected = emptySet())
    }

    fun deleteSelected() = deletePaths(_state.value.selected.toList())

    /** Move or copy [paths] into [dst]; the list refreshes and the cache for both folders is dropped. */
    fun moveTo(paths: List<String>, dst: String, copy: Boolean) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo.move(paths, dst, copy) }
                .onSuccess {
                    listingCache.remove(dst)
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

    suspend fun listFolders(uri: String): List<FileObject> = repo.listFolders(uri)

    // ---- search -----------------------------------------------------------
    //
    // Name search through the listing API's ?name= filter (case-folded), not
    // the /file/search full-text endpoint: that one is off unless the admin
    // enabled FTS, and answered "feature not enabled" on a stock server.

    private var searchJob: Job? = null

    /** Opens search; scoped to the current folder when inside one, otherwise everywhere. */
    fun openSearch() {
        val s = _state.value
        val scope = if (!s.home && !s.virtual && !CrUri.isRoot(s.currentUri)) s.currentUri else null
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

    /** Called as the user types; results are fetched after a short pause. */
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
                val res = repo.list(uri, orderBy = "updated_at", orderDirection = "desc")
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
                val res = repo.list(uri, pageToken = token, orderBy = "updated_at", orderDirection = "desc")
                // A newer query replaced this one while the page was in flight.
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

    /** Creates [name] under [parent]; refreshes if that is the folder on screen. */
    fun mkdirIn(parent: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            runCatching { repo.mkdir(CrUri.join(parent, name)) }
                .onSuccess {
                    listingCache.remove(parent)
                    if (parent == _state.value.currentUri) refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun rename(file: FileObject, newName: String) {
        if (newName.isBlank() || newName == file.name) return
        viewModelScope.launch {
            runCatching { repo.rename(file.path, newName) }
                .onSuccess { refresh() }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun delete(file: FileObject) = deletePaths(listOf(file.path))

    /** Moves to trash and offers Undo, which restores from the trash by origin path. */
    private fun deletePaths(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo.delete(paths) }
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
                // The just-deleted items sit at the top of the trash; page
                // through in case the trash already held more than one page.
                val trashed = mutableListOf<String>()
                var token: String? = null
                var pages = 0
                do {
                    val page = repo.list(
                        Category.TRASH.uri, pageToken = token,
                        orderBy = "updated_at", orderDirection = "desc", pageSize = 200,
                    )
                    trashed += page.files.filter { it.restoreUri in wanted }.map { it.path }
                    token = page.pagination.nextToken
                    pages++
                } while (trashed.size < wanted.size && !token.isNullOrEmpty() && pages < UNDO_MAX_PAGES)
                if (trashed.isEmpty()) error("Couldn't find the items in the trash")
                repo.restore(trashed)
            }
                .onSuccess {
                    listingCache.clear()
                    _state.value = _state.value.copy(snackbar = UiMessage("Restored"))
                    refresh()
                }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    /** Saves the file under filesDir/offline and registers it as a favorite, with the tile showing progress. */
    fun toggleFavorite(context: Context, file: FileObject) {
        if (file.isFolder) return
        val existing = _state.value.favorites.firstOrNull { it.path == file.path }
        if (existing != null) {
            removeFavorite(existing)
            return
        }
        if (file.path in _state.value.downloading) return
        setDownloading(file.path, null)
        viewModelScope.launch {
            runCatching {
                val dir = File(context.filesDir, "offline").apply { mkdirs() }
                val local = File(dir, "${file.path.hashCode()}_${file.name}")
                val url = repo.downloadUrl(file.path)
                repo.downloadToFile(url, local) { done, total ->
                    setDownloading(file.path, if (total > 0) done.toFloat() / total else null)
                }
                favorites.put(
                    FavoriteEntry(
                        path = file.path,
                        name = file.name,
                        size = file.size,
                        localFile = local.absolutePath,
                        savedAt = System.currentTimeMillis(),
                        remoteUpdatedAt = file.updatedAt,
                    )
                )
            }
                .onSuccess { _state.value = _state.value.copy(snackbar = UiMessage("${file.name} available offline")) }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
            clearDownloading(file.path)
        }
    }

    /** Re-downloads a favorite to refresh its local copy. */
    fun refreshFavorite(context: Context, entry: FavoriteEntry) {
        viewModelScope.launch {
            runCatching {
                val url = repo.downloadUrl(entry.path)
                // .part-then-rename keeps the previous copy intact if this fails.
                repo.downloadToFile(url, File(entry.localFile)) { _, _ -> }
                favorites.put(entry.copy(savedAt = System.currentTimeMillis()))
            }
                .onFailure { _state.value = _state.value.copy(snackbar = it.message.toMessage()) }
        }
    }

    fun removeFavorite(entry: FavoriteEntry) {
        viewModelScope.launch {
            File(entry.localFile).delete()
            favorites.remove(entry.path)
        }
    }

    suspend fun shareLink(
        file: FileObject,
        password: String = "",
        expireSeconds: Int = 0,
        downloads: Int = 0,
    ): String = repo.createShare(file.path, password = password, expireSeconds = expireSeconds, downloads = downloads)

    /** Trash: put items back where they were. */
    fun restore(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo.restore(paths) }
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

    /** Trash: remove for good. */
    fun deleteForever(paths: List<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            runCatching { repo.delete(paths, permanently = true) }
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

    /**
     * Resolve thumbnail URLs for the first screenfuls in parallel right after
     * a listing lands, so rows do not each pay a round trip as they scroll in.
     */
    private fun prefetchThumbs(files: List<FileObject>) {
        val wanted = files.filter { it.mayHaveThumbnail && !thumbCache.containsKey(it.id) && it.id !in noThumb }.take(PREFETCH_THUMBS)
        if (wanted.isEmpty()) return
        viewModelScope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(PREFETCH_PARALLELISM)
            wanted.forEach { f ->
                launch { gate.withPermit { runCatching { thumbUrl(f) } } }
            }
        }
    }

    suspend fun thumbUrl(file: FileObject): String? {
        if (!file.mayHaveThumbnail || file.id in noThumb) return null
        thumbCache[file.id]?.let { (url, fetchedAt) ->
            if (System.currentTimeMillis() - fetchedAt < THUMB_TTL_MS) return url
        }
        val url = repo.thumbUrl(file.path)
        if (url == null) noThumb.add(file.id)
        else thumbCache[file.id] = url to System.currentTimeMillis()
        return url
    }

    fun consumeSnackbar() {
        _state.value = _state.value.copy(snackbar = null)
    }

    private fun String?.toMessage(): UiMessage? = this?.let { UiMessage(it) }

    /**
     * Folders always stay on top like the Files app. The server's name order is
     * case-sensitive (uppercase first), which reads as random to people, so the
     * name sort is redone here case-insensitively; size and date come as-is.
     */
    private fun sortFiles(files: List<FileObject>): List<FileObject> {
        val sort = _state.value.view.sort
        val byType = compareByDescending<FileObject> { it.isFolder }
        if (sort.by != SortBy.NAME) return files.sortedWith(byType)
        val byName = compareBy<FileObject, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        return files.sortedWith(byType.then(if (sort.ascending) byName else byName.reversed()))
    }
}
