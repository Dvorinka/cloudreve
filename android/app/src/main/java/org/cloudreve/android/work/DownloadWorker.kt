package org.cloudreve.android.work

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.cloudreve.android.CloudreveApp
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.ApiException
import org.cloudreve.android.data.DownloadedEntry
import org.cloudreve.android.data.FavoriteEntry
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.ui.files.formatSize
import org.cloudreve.android.util.CrUri
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.URLConnection
import java.util.UUID

/**
 * Runs downloads and "Keep offline" saves in WorkManager so transfers survive
 * leaving the folder or hiding the app, post reliable Android progress/result
 * notifications, and record local copies in [org.cloudreve.android.data.DownloadStore]
 * or [org.cloudreve.android.data.FavoritesStore].
 */
class DownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private var lastNotifiedAt = 0L
    private var lastProgressAt = 0L

    override suspend fun doWork(): Result {
        val accountId = inputData.getString(KEY_ACCOUNT_ID) ?: AccountStore.DEFAULT_ACCOUNT_ID
        val path = inputData.getString(KEY_PATH) ?: return Result.failure()
        val fileId = inputData.getString(KEY_FILE_ID).orEmpty()
        val name = inputData.getString(KEY_NAME) ?: CrUri.fileName(path)
        val expectedSize = inputData.getLong(KEY_SIZE, -1L)
        val remoteUpdatedAt = inputData.getString(KEY_UPDATED_AT).orEmpty()
        val archive = inputData.getBoolean(KEY_ARCHIVE, false)
        val mode = inputData.getString(KEY_MODE) ?: MODE_SAVE_TO_DEVICE

        val app = applicationContext as CloudreveApp
        val repo = app.clientPool.repositoryFor(accountId)
        val displayName = if (archive) "$name.zip" else name
        val notifId = progressNotifId(id)
        val doneNotifId = resultNotifId(accountId, path)

        TransferNotifications.ensureChannels(applicationContext)
        setProgress(
            workDataOf(
                KEY_ACCOUNT_ID to accountId,
                KEY_PATH to path,
                KEY_NAME to displayName,
                KEY_MODE to mode,
                KEY_DONE to 0L,
                KEY_TOTAL to expectedSize.coerceAtLeast(0L),
                KEY_SPEED_BPS to 0L,
            ),
        )
        TransferNotifications.safeSetForeground(
            this,
            notifId,
            buildProgressNotification(displayName, 0L, expectedSize, null, mode),
        )

        val startedAt = SystemClock.elapsedRealtime()
        var contentUriString = ""
        var localFilePath = ""
        var mimeType = ""
        var downloadedBytes = 0L

        return try {
            val url = repo.downloadUrl(path, archive = archive)
            mimeType = if (archive) "application/zip"
            else URLConnection.guessContentTypeFromName(displayName) ?: "application/octet-stream"

            if (mode == MODE_KEEP_OFFLINE) {
                val dir = File(applicationContext.filesDir, "offline").apply { mkdirs() }
                val safeName = displayName.replace(Regex("[/\\\\:*?\"<>|]"), "_")
                val dest = File(dir, "${accountId}_${path.hashCode()}_$safeName")
                repo.downloadToFile(url, dest) { done, total ->
                    downloadedBytes = done
                    reportProgress(notifId, accountId, path, displayName, mode, done, total.takeIf { it > 0 } ?: expectedSize, startedAt)
                }
                localFilePath = dest.absolutePath
                app.favoritesStore.put(
                    FavoriteEntry(
                        accountId = accountId,
                        path = path,
                        name = name,
                        size = downloadedBytes.takeIf { it > 0L } ?: expectedSize.coerceAtLeast(0L),
                        localFile = localFilePath,
                        savedAt = System.currentTimeMillis(),
                        remoteUpdatedAt = remoteUpdatedAt,
                    ),
                )
            } else {
                val saved = saveToDevice(repo, url, displayName, mimeType, expectedSize) { done, total ->
                    downloadedBytes = done
                    reportProgress(notifId, accountId, path, displayName, mode, done, total.takeIf { it > 0 } ?: expectedSize, startedAt)
                }
                contentUriString = saved.contentUri
                localFilePath = saved.localPath
                app.downloadStore.put(
                    DownloadedEntry(
                        accountId = accountId,
                        path = path,
                        fileId = fileId,
                        name = displayName,
                        size = downloadedBytes.takeIf { it > 0L } ?: expectedSize.coerceAtLeast(0L),
                        remoteUpdatedAt = remoteUpdatedAt,
                        contentUri = contentUriString,
                        localPath = localFilePath,
                        mimeType = mimeType,
                        downloadedAt = System.currentTimeMillis(),
                        isArchive = archive,
                    ),
                )
            }

            TransferNotifications.cancel(applicationContext, notifId)
            val title = if (mode == MODE_KEEP_OFFLINE) "Available offline" else "Download complete"
            val summary = buildString {
                append(displayName)
                if (downloadedBytes > 0L) append(" (${formatSize(downloadedBytes)})")
            }
            val openIntent = TransferNotifications.openFileIntent(
                applicationContext,
                contentUri = contentUriString.ifBlank { null },
                localPath = localFilePath.ifBlank { null },
                mimeType = mimeType,
                requestCode = doneNotifId,
            )
            TransferNotifications.notifyIfAllowed(
                applicationContext,
                doneNotifId,
                TransferNotifications.statusNotification(
                    applicationContext,
                    smallIcon = android.R.drawable.stat_sys_download_done,
                    title = title,
                    text = summary,
                    contentIntent = openIntent,
                ),
            )
            Result.success(
                workDataOf(
                    KEY_ACCOUNT_ID to accountId,
                    KEY_PATH to path,
                    KEY_NAME to displayName,
                    KEY_MODE to mode,
                    KEY_DONE to downloadedBytes,
                    KEY_CONTENT_URI to contentUriString,
                    KEY_LOCAL_PATH to localFilePath,
                ),
            )
        } catch (e: CancellationException) {
            TransferNotifications.cancel(applicationContext, notifId)
            throw e
        } catch (e: Exception) {
            TransferNotifications.cancel(applicationContext, notifId)
            val message = e.message ?: "Download failed"
            TransferNotifications.notifyIfAllowed(
                applicationContext,
                doneNotifId,
                TransferNotifications.statusNotification(
                    applicationContext,
                    smallIcon = android.R.drawable.stat_notify_error,
                    title = "Download failed",
                    text = "$displayName: $message",
                    contentIntent = TransferNotifications.openAppIntent(applicationContext, tab = "activity", requestCode = doneNotifId),
                ),
            )
            Result.failure(
                workDataOf(
                    KEY_ACCOUNT_ID to accountId,
                    KEY_PATH to path,
                    KEY_NAME to displayName,
                    KEY_MODE to mode,
                    KEY_ERROR to message,
                ),
            )
        }
    }

    private data class SavedTarget(val contentUri: String = "", val localPath: String = "")

    private suspend fun saveToDevice(
        repo: FileRepository,
        url: String,
        displayName: String,
        mimeType: String,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ): SavedTarget {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = applicationContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Cloudreve")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw ApiException(-1, "Could not create download")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    streamResponseTo(repo, url, out, expectedSize, onProgress)
                } ?: throw ApiException(-1, "Could not open download destination")
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null,
            )
            return SavedTarget(contentUri = uri.toString())
        }

        val dir = applicationContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(applicationContext.filesDir, "downloads")
        dir.mkdirs()
        var dest = File(dir, displayName)
        var n = 1
        while (dest.exists()) {
            val dot = displayName.lastIndexOf('.').takeIf { it > 0 } ?: displayName.length
            dest = File(dir, "${displayName.substring(0, dot)} ($n)${displayName.substring(dot)}")
            n++
        }
        repo.downloadToFile(url, dest, onProgress)
        return SavedTarget(localPath = dest.absolutePath)
    }

    private suspend fun streamResponseTo(
        repo: FileRepository,
        url: String,
        out: OutputStream,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        val resp = repo.download(url)
        if (!resp.isSuccessful) throw ApiException(resp.code(), "Download failed: HTTP ${resp.code()}")
        val body = resp.body() ?: throw ApiException(-1, "Empty download")
        val total = body.contentLength().takeIf { it > 0L } ?: expectedSize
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
                    onProgress(done, total)
                }
            }
        }
    }

    private fun reportProgress(
        notifId: Int,
        accountId: String,
        path: String,
        name: String,
        mode: String,
        done: Long,
        total: Long,
        startedAt: Long,
    ) {
        val now = SystemClock.elapsedRealtime()
        val elapsed = (now - startedAt).coerceAtLeast(1L)
        val speedBps = if (done > 0L && elapsed >= 150L) (done * 1000L / elapsed) else null
        val isComplete = total > 0L && done >= total

        if (isComplete || now - lastProgressAt >= PROGRESS_INTERVAL_MS) {
            lastProgressAt = now
            setProgressAsync(
                workDataOf(
                    KEY_ACCOUNT_ID to accountId,
                    KEY_PATH to path,
                    KEY_NAME to name,
                    KEY_MODE to mode,
                    KEY_DONE to done,
                    KEY_TOTAL to total.coerceAtLeast(0L),
                    KEY_SPEED_BPS to (speedBps ?: 0L),
                ),
            )
        }
        if (isComplete || now - lastNotifiedAt >= NOTIFY_INTERVAL_MS) {
            lastNotifiedAt = now
            TransferNotifications.safeSetForegroundAsync(
                this,
                notifId,
                buildProgressNotification(name, done, total, speedBps, mode),
            )
        }
    }

    private fun buildProgressNotification(
        name: String,
        done: Long,
        total: Long,
        speedBps: Long?,
        mode: String,
    ) = NotificationCompat.Builder(applicationContext, TransferNotifications.CHANNEL_PROGRESS)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(if (mode == MODE_KEEP_OFFLINE) "Saving offline" else "Downloading")
        .setContentText("$name - ${TransferNotifications.formatTransferProgress(done, total, speedBps)}")
        .setProgress(100, if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0, total <= 0L)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(TransferNotifications.openAppIntent(applicationContext, tab = "activity"))
        .addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Cancel",
            WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
        )
        .build()

    companion object {
        const val TAG = "download"
        const val MODE_SAVE_TO_DEVICE = "save"
        const val MODE_KEEP_OFFLINE = "offline"

        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_PATH = "path"
        const val KEY_FILE_ID = "file_id"
        const val KEY_NAME = "name"
        const val KEY_SIZE = "size"
        const val KEY_UPDATED_AT = "updated_at"
        const val KEY_ARCHIVE = "archive"
        const val KEY_MODE = "mode"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SPEED_BPS = "speed_bps"
        const val KEY_CONTENT_URI = "content_uri"
        const val KEY_LOCAL_PATH = "local_path"
        const val KEY_ERROR = "error"

        private const val PROGRESS_INTERVAL_MS = 200L
        private const val NOTIFY_INTERVAL_MS = 400L

        private fun progressNotifId(workId: UUID): Int = 10000 + (workId.hashCode() and 0x7FFF)
        private fun resultNotifId(accountId: String, path: String): Int = 50000 + (("$accountId|$path").hashCode() and 0x7FFF)

        fun enqueueSave(
            context: Context,
            accountId: String,
            path: String,
            fileId: String,
            name: String,
            size: Long,
            updatedAt: String,
            archive: Boolean = false,
            replaceExisting: Boolean = false,
        ) {
            enqueue(
                context = context,
                accountId = accountId,
                path = path,
                fileId = fileId,
                name = name,
                size = size,
                updatedAt = updatedAt,
                archive = archive,
                mode = MODE_SAVE_TO_DEVICE,
                replaceExisting = replaceExisting,
            )
        }

        fun enqueueKeepOffline(
            context: Context,
            accountId: String,
            path: String,
            fileId: String,
            name: String,
            size: Long,
            updatedAt: String,
            replaceExisting: Boolean = false,
        ) {
            enqueue(
                context = context,
                accountId = accountId,
                path = path,
                fileId = fileId,
                name = name,
                size = size,
                updatedAt = updatedAt,
                archive = false,
                mode = MODE_KEEP_OFFLINE,
                replaceExisting = replaceExisting,
            )
        }

        private fun enqueue(
            context: Context,
            accountId: String,
            path: String,
            fileId: String,
            name: String,
            size: Long,
            updatedAt: String,
            archive: Boolean,
            mode: String,
            replaceExisting: Boolean,
        ) {
            val data = Data.Builder()
                .putString(KEY_ACCOUNT_ID, accountId)
                .putString(KEY_PATH, path)
                .putString(KEY_FILE_ID, fileId)
                .putString(KEY_NAME, name)
                .putLong(KEY_SIZE, size)
                .putString(KEY_UPDATED_AT, updatedAt)
                .putBoolean(KEY_ARCHIVE, archive)
                .putString(KEY_MODE, mode)
                .build()
            val req = OneTimeWorkRequestBuilder<DownloadWorker>()
                .addTag(TAG)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(data)
                .build()
            val uniqueKey = "dl:${mode}:${accountId}:${CrUri.canonical(path).hashCode()}"
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueKey,
                if (replaceExisting) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

/** In-app view of one download/offline-save request derived from [WorkInfo]. */
data class DownloadStatus(
    val id: UUID,
    val state: WorkInfo.State,
    val accountId: String,
    val path: String,
    val name: String,
    val mode: String,
    val done: Long,
    val total: Long,
    val speedBps: Long,
    val error: String?,
) {
    val active: Boolean get() = !state.isFinished
    val fraction: Float?
        get() = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null

    companion object {
        fun from(info: WorkInfo): DownloadStatus {
            val p = info.progress
            val o = info.outputData
            return DownloadStatus(
                id = info.id,
                state = info.state,
                accountId = p.getString(DownloadWorker.KEY_ACCOUNT_ID)
                    ?: o.getString(DownloadWorker.KEY_ACCOUNT_ID)
                    ?: AccountStore.DEFAULT_ACCOUNT_ID,
                path = p.getString(DownloadWorker.KEY_PATH) ?: o.getString(DownloadWorker.KEY_PATH).orEmpty(),
                name = p.getString(DownloadWorker.KEY_NAME) ?: o.getString(DownloadWorker.KEY_NAME).orEmpty(),
                mode = p.getString(DownloadWorker.KEY_MODE) ?: o.getString(DownloadWorker.KEY_MODE) ?: DownloadWorker.MODE_SAVE_TO_DEVICE,
                done = p.getLong(DownloadWorker.KEY_DONE, o.getLong(DownloadWorker.KEY_DONE, 0L)),
                total = p.getLong(DownloadWorker.KEY_TOTAL, 0L),
                speedBps = p.getLong(DownloadWorker.KEY_SPEED_BPS, 0L),
                error = o.getString(DownloadWorker.KEY_ERROR),
            )
        }
    }
}
