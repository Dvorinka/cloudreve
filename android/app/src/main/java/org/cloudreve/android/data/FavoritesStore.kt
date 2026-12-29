package org.cloudreve.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.cloudreve.android.util.CrUri

private val Context.favoritesStore by preferencesDataStore(name = "favorites")

@Serializable
data class FavoriteEntry(
    /** Account owning this offline copy; default keeps pre-multi-account entries intact. */
    val accountId: String = AccountStore.DEFAULT_ACCOUNT_ID,
    /** cloudreve:// URI of the remote file. */
    val path: String,
    val name: String,
    val size: Long,
    /** Absolute local path under filesDir/offline. */
    val localFile: String,
    val savedAt: Long,
    /** Remote updated_at at download time - staleness signal for refresh. */
    val remoteUpdatedAt: String = "",
) {
    val canonicalKey: String get() = "$accountId|${CrUri.canonical(path)}"
}

/**
 * Offline-favorite registry: (accountId, remote path) -> downloaded local copy.
 * JSON list in DataStore.
 */
class FavoritesStore(private val context: Context) {

    private object Keys {
        val entriesJson = stringPreferencesKey("entries_json")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val entries: Flow<List<FavoriteEntry>> = context.favoritesStore.data.map {
        decode(it[Keys.entriesJson])
    }

    fun entriesFor(accountId: String): Flow<List<FavoriteEntry>> = entries.map { list ->
        list.filter { it.accountId == accountId }
    }

    suspend fun listNow(): List<FavoriteEntry> = entries.first()

    suspend fun find(accountId: String, path: String): FavoriteEntry? {
        val key = "$accountId|${CrUri.canonical(path)}"
        return listNow().firstOrNull { it.canonicalKey == key }
    }

    suspend fun put(entry: FavoriteEntry) {
        context.favoritesStore.edit { prefs ->
            val list = decode(prefs[Keys.entriesJson])
                .filterNot { it.canonicalKey == entry.canonicalKey } + entry
            prefs[Keys.entriesJson] = json.encodeToString(list)
        }
    }

    suspend fun remove(path: String, accountId: String = AccountStore.DEFAULT_ACCOUNT_ID) {
        val key = "$accountId|${CrUri.canonical(path)}"
        context.favoritesStore.edit { prefs ->
            val list = decode(prefs[Keys.entriesJson]).filterNot {
                it.canonicalKey == key || (accountId == AccountStore.DEFAULT_ACCOUNT_ID && it.path == path)
            }
            prefs[Keys.entriesJson] = json.encodeToString(list)
        }
    }

    private fun decode(raw: String?): List<FavoriteEntry> =
        raw?.let {
            runCatching { json.decodeFromString<List<FavoriteEntry>>(it) }.getOrNull()
        } ?: emptyList()
}
