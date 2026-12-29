package org.cloudreve.android.data

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.util.CrUri
import java.io.File

private val Context.downloadsStore by preferencesDataStore(name = "downloads")

enum class DownloadBadgeState {
    NONE,
    DOWNLOADED,
    OFFLINE,
    STALE,
}

@Serializable
data class DownloadedEntry(
    val accountId: String = AccountStore.DEFAULT_ACCOUNT_ID,
    val path: String,
    val fileId: String = "",
    val name: String,
    val size: Long = 0L,
    val remoteUpdatedAt: String = "",
    val contentUri: String = "",
    val localPath: String = "",
    val mimeType: String = "",
    val downloadedAt: Long,
    val isArchive: Boolean = false,
) {
    val canonicalKey: String get() = "$accountId|${CrUri.canonical(path)}"
}

/**
 * Pure badge classification so downloaded/offline/stale states remain
 * consistent across Home, FileList, FileGrid, Search, ActionSheet, and Preview.
 */
fun downloadStateFor(
    file: FileObject,
    downloaded: DownloadedEntry?,
    favorite: FavoriteEntry?,
): DownloadBadgeState {
    if (favorite != null) {
        val stale = favorite.remoteUpdatedAt.isNotBlank() &&
            file.updatedAt.isNotBlank() &&
            favorite.remoteUpdatedAt != file.updatedAt
        return if (stale) DownloadBadgeState.STALE else DownloadBadgeState.OFFLINE
    }
    if (downloaded != null) {
        val timeChanged = downloaded.remoteUpdatedAt.isNotBlank() &&
            file.updatedAt.isNotBlank() &&
            downloaded.remoteUpdatedAt != file.updatedAt
        val sizeChanged = !downloaded.isArchive &&
            downloaded.size > 0L &&
            file.size > 0L &&
            downloaded.size != file.size
        return if (timeChanged || sizeChanged) DownloadBadgeState.STALE else DownloadBadgeState.DOWNLOADED
    }
    return DownloadBadgeState.NONE
}

/**
 * Remembers every file saved to the device (MediaStore or app storage) so the
 * app highlights downloaded items across restarts and reuses local copies
 * instead of re-downloading.
 */
class DownloadStore(private val context: Context) {

    private object Keys {
        val entriesJson = stringPreferencesKey("entries_json")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val entries: Flow<List<DownloadedEntry>> = context.downloadsStore.data.map { prefs ->
        decode(prefs[Keys.entriesJson])
    }

    fun entriesFor(accountId: String): Flow<List<DownloadedEntry>> = entries.map { list ->
        list.filter { it.accountId == accountId }
    }

    suspend fun listNow(): List<DownloadedEntry> = entries.first()

    suspend fun find(accountId: String, path: String): DownloadedEntry? {
        val key = "$accountId|${CrUri.canonical(path)}"
        return listNow().firstOrNull { it.canonicalKey == key }
    }

    suspend fun put(entry: DownloadedEntry) {
        context.downloadsStore.edit { prefs ->
            val list = decode(prefs[Keys.entriesJson])
                .filterNot { it.canonicalKey == entry.canonicalKey } + entry
            prefs[Keys.entriesJson] = json.encodeToString(list)
        }
    }

    suspend fun remove(accountId: String, path: String) {
        val key = "$accountId|${CrUri.canonical(path)}"
        context.downloadsStore.edit { prefs ->
            val list = decode(prefs[Keys.entriesJson]).filterNot { it.canonicalKey == key }
            prefs[Keys.entriesJson] = json.encodeToString(list)
        }
    }

    /**
     * Checks whether the underlying local file or MediaStore URI still exists
     * and contains bytes.
     */
    fun isLocallyAvailable(entry: DownloadedEntry): Boolean {
        if (entry.localPath.isNotBlank()) {
            val file = File(entry.localPath)
            if (file.isFile && (file.length() > 0L || entry.size == 0L)) return true
        }
        if (entry.contentUri.isNotBlank()) {
            val ok = runCatching {
                val uri = Uri.parse(entry.contentUri)
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length != 0L || entry.size == 0L
                } ?: false
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** Drops entries whose file or MediaStore item was deleted externally. */
    suspend fun pruneMissing() {
        val current = listNow()
        if (current.isEmpty()) return
        val kept = current.filter { isLocallyAvailable(it) }
        if (kept.size != current.size) {
            context.downloadsStore.edit { prefs ->
                prefs[Keys.entriesJson] = json.encodeToString(kept)
            }
        }
    }

    private fun decode(raw: String?): List<DownloadedEntry> =
        raw?.let {
            runCatching { json.decodeFromString<List<DownloadedEntry>>(it) }.getOrNull()
        } ?: emptyList()
}
