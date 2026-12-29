package org.cloudreve.android.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import org.cloudreve.android.MainActivity
import org.cloudreve.android.ui.files.formatSize
import java.io.File

/**
 * Shared notification plumbing for downloads, uploads, camera backup, and
 * folder sync across Android 9-16. Progress lives on a low-importance silent
 * channel; completion and error alerts land on a default-importance channel so
 * users always see outcomes after leaving the app.
 */
object TransferNotifications {
    private const val TAG = "TransferNotifs"

    const val CHANNEL_PROGRESS = "transfers_progress"
    const val CHANNEL_STATUS = "transfers_status"
    const val EXTRA_OPEN_TAB = "org.cloudreve.android.EXTRA_OPEN_TAB"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROGRESS,
                "Active transfers",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Live progress for uploads, downloads, and sync"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_STATUS,
                "Transfer results",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Completion and failure alerts for file transfers"
            },
        )
    }

    /**
     * Checks whether the system currently permits posting notifications.
     */
    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    // canPost checks POST_NOTIFICATIONS, and runCatching handles revocation during posting.
    @SuppressLint("MissingPermission")
    fun notifyIfAllowed(context: Context, notifId: Int, notification: Notification) {
        ensureChannels(context)
        if (!canPost(context)) return
        runCatching {
            NotificationManagerCompat.from(context).notify(notifId, notification)
        }.onFailure { err ->
            Log.w(TAG, "Failed to post notification $notifId", err)
        }
    }

    fun cancel(context: Context, notifId: Int) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(notifId)
        }
    }

    /**
     * Promotes [worker] to a dataSync foreground service when Android allows
     * it. On Android 12-16 background restrictions may throw
     * ForegroundServiceStartNotAllowedException/IllegalStateException; in that
     * case we fall back to posting a regular notification so progress remains visible.
     */
    suspend fun safeSetForeground(worker: CoroutineWorker, notifId: Int, notification: Notification) {
        val ctx = worker.applicationContext
        ensureChannels(ctx)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
        try {
            worker.setForeground(info)
        } catch (e: Exception) {
            Log.w(TAG, "setForeground fallback for notif $notifId: ${e.javaClass.simpleName}: ${e.message}")
            notifyIfAllowed(ctx, notifId, notification)
        }
    }

    /**
     * Best-effort non-suspending variant for OkHttp progress callbacks.
     */
    fun safeSetForegroundAsync(worker: CoroutineWorker, notifId: Int, notification: Notification) {
        val ctx = worker.applicationContext
        ensureChannels(ctx)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
        try {
            worker.setForegroundAsync(info)
        } catch (e: Exception) {
            Log.w(TAG, "setForegroundAsync fallback for notif $notifId: ${e.javaClass.simpleName}")
            notifyIfAllowed(ctx, notifId, notification)
        }
    }

    fun openAppIntent(context: Context, tab: String = "activity", requestCode: Int = tab.hashCode()): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, tab)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun openFileIntent(
        context: Context,
        contentUri: String?,
        localPath: String?,
        mimeType: String?,
        requestCode: Int,
    ): PendingIntent {
        val uri: Uri? = when {
            !contentUri.isNullOrBlank() -> runCatching { Uri.parse(contentUri) }.getOrNull()
            !localPath.isNullOrBlank() -> runCatching {
                val file = File(localPath)
                if (file.isFile) {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                } else null
            }.getOrNull()
            else -> null
        }
        if (uri == null) return openAppIntent(context, tab = "offline", requestCode = requestCode)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType?.takeIf { it.isNotBlank() } ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            view,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun statusNotification(
        context: Context,
        smallIcon: Int,
        title: String,
        text: String,
        contentIntent: PendingIntent,
    ): Notification = NotificationCompat.Builder(context, CHANNEL_STATUS)
        .setSmallIcon(smallIcon)
        .setContentTitle(title)
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setContentIntent(contentIntent)
        .setAutoCancel(true)
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .build()

    /**
     * Compact progress summary, e.g. "42% - 12.4 MB / 29.5 MB - 18.2 MB/s".
     */
    fun formatTransferProgress(done: Long, total: Long, speedBps: Long? = null): String {
        val parts = mutableListOf<String>()
        if (total > 0L) {
            val pct = ((done.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            parts += "$pct%"
            parts += "${formatSize(done)} / ${formatSize(total)}"
        } else if (done > 0L) {
            parts += formatSize(done)
        } else {
            parts += "Starting..."
        }
        if (speedBps != null && speedBps > 0L) {
            parts += "${formatSize(speedBps)}/s"
        }
        return parts.joinToString(" - ")
    }
}
