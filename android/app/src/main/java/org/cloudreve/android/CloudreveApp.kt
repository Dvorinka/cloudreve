package org.cloudreve.android

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.google.android.play.core.appupdate.AppUpdateInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.cloudreve.android.api.AccountClientPool
import org.cloudreve.android.api.ApiClient
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.BackupStats
import org.cloudreve.android.data.CameraUploadSettings
import org.cloudreve.android.data.DownloadStore
import org.cloudreve.android.data.FavoritesStore
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.data.SessionManager
import org.cloudreve.android.data.SyncFolderSettings
import org.cloudreve.android.data.TaskNotifySettings
import org.cloudreve.android.data.ViewSettings
import org.cloudreve.android.data.backup.BackupLedger
import org.cloudreve.android.network.EndpointRouter
import org.cloudreve.android.work.TransferNotifications

class CloudreveApp : Application(), ImageLoaderFactory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** OAuth code+state arriving via the `cloudreve://mount` deep link. */
    data class OAuthCallback(val code: String, val state: String)
    val oauthCallback = MutableStateFlow<OAuthCallback?>(null)

    /** Pending Play in-app update, set by MainActivity's update check. */
    val playUpdateAvailable = MutableStateFlow<AppUpdateInfo?>(null)

    /** `cloudreve://` link arriving via ACTION_VIEW (not the OAuth `mount` one). */
    val deepLink = MutableStateFlow<String?>(null)

    /** Notification tap request to open a top-level tab ("home", "files", "offline", "activity"). */
    val openTabRequest = MutableStateFlow<String?>(null)

    @Volatile
    private var cachedActiveAccountId: String = AccountStore.DEFAULT_ACCOUNT_ID

    lateinit var accountStore: AccountStore
        private set
    lateinit var endpointRouter: EndpointRouter
        private set
    lateinit var clientPool: AccountClientPool
        private set
    lateinit var sessionManager: SessionManager
        private set
    lateinit var downloadStore: DownloadStore
        private set
    lateinit var cameraUploadSettings: CameraUploadSettings
    lateinit var favoritesStore: FavoritesStore
        private set
    lateinit var taskNotifySettings: TaskNotifySettings
    lateinit var syncFolderSettings: SyncFolderSettings
        private set
    lateinit var viewSettings: ViewSettings
        private set
    lateinit var backupLedger: BackupLedger
        private set
    lateinit var backupStats: BackupStats
        private set

    val apiClient: ApiClient
        get() = clientPool.clientFor(cachedActiveAccountId)

    val fileRepository: FileRepository
        get() = clientPool.repositoryFor(cachedActiveAccountId)

    override fun onCreate() {
        super.onCreate()
        TransferNotifications.ensureChannels(this)
        accountStore = AccountStore(this)
        sessionManager = SessionManager(this, accountStore)
        endpointRouter = EndpointRouter(this, accountStore, appScope)
        clientPool = AccountClientPool(accountStore, endpointRouter)
        downloadStore = DownloadStore(this)
        cameraUploadSettings = CameraUploadSettings(this)
        favoritesStore = FavoritesStore(this)
        taskNotifySettings = TaskNotifySettings(this)
        syncFolderSettings = SyncFolderSettings(this)
        viewSettings = ViewSettings(this)
        backupLedger = BackupLedger(this)
        backupStats = BackupStats(this, cameraUploadSettings, backupLedger)

        appScope.launch {
            accountStore.ensureMigrated()
            downloadStore.pruneMissing()
        }
        appScope.launch {
            accountStore.activeAccount.collect { acc ->
                if (acc != null) cachedActiveAccountId = acc.id
            }
        }
        endpointRouter.startNetworkMonitoring()
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(100L * 1024L * 1024L)
                    .build()
            }
            .respectCacheHeaders(false)
            .networkObserverEnabled(false)
            .crossfade(true)
            .build()
}
