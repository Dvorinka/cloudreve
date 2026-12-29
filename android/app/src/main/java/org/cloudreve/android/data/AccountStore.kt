package org.cloudreve.android.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.UUID

private val Context.accountsDataStore by preferencesDataStore(name = "accounts")
internal val Context.legacySessionDataStore by preferencesDataStore(name = "session")

@Serializable
enum class RoutingMode {
    AUTO,
    PREFER_LOCAL,
    PUBLIC_ONLY,
}

@Serializable
data class DriveAccount(
    val id: String = AccountStore.DEFAULT_ACCOUNT_ID,
    val label: String = "",
    val accentColor: Long = AccountStore.DRIVE_ACCENTS.first(),
    val primaryUrl: String = "",
    val alternateUrls: List<String> = emptyList(),
    val routingMode: RoutingMode = RoutingMode.AUTO,
    val pinnedInstanceId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val accessExpiresAt: Long = 0L,
    val userEmail: String = "",
    val userNick: String = "",
    val userId: String = "",
) {
    val isSignedIn: Boolean get() = refreshToken.isNotEmpty() && primaryUrl.isNotEmpty()
    val displayLabel: String get() = label.ifBlank { hostLabel(primaryUrl) }
    val allEndpoints: List<String>
        get() = buildList {
            if (primaryUrl.isNotEmpty()) add(primaryUrl)
            alternateUrls.forEach { if (it.isNotEmpty() && it != primaryUrl) add(it) }
        }
}

/**
 * Returns true for hosts that are typically reachable over LAN, loopback,
 * CGNAT mesh (NetBird/Tailscale), or mDNS without public TLS certificates.
 */
fun isLikelyLocalHost(host: String): Boolean {
    val h = host.trim().trimStart('[').trimEnd(']').lowercase()
    if (h.isEmpty()) return false
    if (h == "localhost" || h == "::1" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) {
        return true
    }
    val parts = h.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    val (a, b) = octets
    return a == 10 ||
        a == 127 ||
        (a == 192 && b == 168) ||
        (a == 172 && b in 16..31) ||
        (a == 100 && b in 64..127) ||
        (a == 169 && b == 254)
}

/**
 * Normalizes a user-entered server URL: trims whitespace and trailing slashes.
 * If no scheme is given, local/LAN/mesh hosts default to `http://` and public
 * domains default to `https://`.
 */
fun normalizeEndpointUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty() || trimmed.contains("://")) return trimmed
    val hostPart = trimmed.substringBefore('/').substringBeforeLast(':', trimmed.substringBefore('/'))
    val scheme = if (isLikelyLocalHost(hostPart)) "http" else "https"
    return "$scheme://$trimmed"
}

/** Extracts a concise host string from a URL for fallback labels. */
fun hostLabel(url: String): String =
    runCatching { URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: url.removePrefix("https://").removePrefix("http://").trimEnd('/')

fun sanitizeAlternateUrls(primaryUrl: String, rawAlternates: List<String>): List<String> {
    val normalizedPrimary = normalizeEndpointUrl(primaryUrl)
    return rawAlternates
        .map { normalizeEndpointUrl(it) }
        .filter { it.isNotEmpty() && it != normalizedPrimary }
        .distinct()
}

/**
 * Persistent multi-account registry for Cloudreve drives. Migrates any legacy
 * single-session entry from the `session` DataStore once without clearing
 * tokens or forcing re-login.
 */
class AccountStore(private val context: Context) {

    private object Keys {
        val accountsJson = stringPreferencesKey("accounts_json")
        val activeAccountId = stringPreferencesKey("active_account_id")
        val migratedV1 = booleanPreferencesKey("migrated_v1")
    }

    private object LegacyKeys {
        val serverUrl = stringPreferencesKey("server_url")
        val accessToken = stringPreferencesKey("access_token")
        val refreshToken = stringPreferencesKey("refresh_token")
        val accessExpiresAt = androidx.datastore.preferences.core.longPreferencesKey("access_expires_at")
        val userEmail = stringPreferencesKey("user_email")
        val userNick = stringPreferencesKey("user_nick")
        val userId = stringPreferencesKey("user_id")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val migrationMutex = Mutex()

    @Volatile
    private var migrationChecked = false

    val accounts: Flow<List<DriveAccount>> = context.accountsDataStore.data.map { prefs ->
        decode(prefs[Keys.accountsJson])
    }

    val activeAccountId: Flow<String?> = context.accountsDataStore.data.map { prefs ->
        prefs[Keys.activeAccountId]
    }

    val activeAccount: Flow<DriveAccount?> = context.accountsDataStore.data.map { prefs ->
        val list = decode(prefs[Keys.accountsJson])
        val id = prefs[Keys.activeAccountId]
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    /** Ensures any pre-upgrade single-account session is migrated into this store. */
    suspend fun ensureMigrated() {
        if (migrationChecked) return
        migrationMutex.withLock {
            if (migrationChecked) return
            val current = context.accountsDataStore.data.first()
            if (current[Keys.migratedV1] == true) {
                migrationChecked = true
                return
            }
            val legacy = context.legacySessionDataStore.data.first()
            context.accountsDataStore.edit { prefs ->
                if (prefs[Keys.migratedV1] == true) return@edit
                val existing = decode(prefs[Keys.accountsJson])
                if (existing.isEmpty()) {
                    val migrated = buildMigratedAccount(legacy)
                    if (migrated != null) {
                        prefs[Keys.accountsJson] = json.encodeToString(listOf(migrated))
                        prefs[Keys.activeAccountId] = migrated.id
                    }
                }
                prefs[Keys.migratedV1] = true
            }
            migrationChecked = true
        }
    }

    suspend fun accountsNow(): List<DriveAccount> {
        ensureMigrated()
        return accounts.first()
    }

    suspend fun activeAccountIdNow(): String? {
        ensureMigrated()
        return activeAccountId.first() ?: accountsNow().firstOrNull()?.id
    }

    suspend fun activeAccountNow(): DriveAccount? {
        ensureMigrated()
        return activeAccount.first()
    }

    suspend fun getAccount(id: String): DriveAccount? =
        accountsNow().firstOrNull { it.id == id }

    suspend fun setActiveAccount(id: String) {
        ensureMigrated()
        context.accountsDataStore.edit { prefs ->
            val list = decode(prefs[Keys.accountsJson])
            if (list.any { it.id == id }) {
                prefs[Keys.activeAccountId] = id
            }
        }
    }

    suspend fun upsertAccount(account: DriveAccount, makeActive: Boolean = true) {
        ensureMigrated()
        val normalizedPrimary = normalizeEndpointUrl(account.primaryUrl)
        val cleaned = account.copy(
            primaryUrl = normalizedPrimary,
            alternateUrls = sanitizeAlternateUrls(normalizedPrimary, account.alternateUrls),
            label = account.label.trim(),
        )
        context.accountsDataStore.edit { prefs ->
            val list = decode(prefs[Keys.accountsJson]).toMutableList()
            val idx = list.indexOfFirst { it.id == cleaned.id }
            if (idx >= 0) list[idx] = cleaned else list.add(cleaned)
            prefs[Keys.accountsJson] = json.encodeToString(list)
            if (makeActive || prefs[Keys.activeAccountId].isNullOrEmpty()) {
                prefs[Keys.activeAccountId] = cleaned.id
            }
        }
    }

    suspend fun updateTokens(
        id: String,
        accessToken: String,
        refreshToken: String,
        accessExpiresAt: Long,
    ) {
        updateAccount(id) {
            it.copy(
                accessToken = accessToken,
                refreshToken = refreshToken,
                accessExpiresAt = accessExpiresAt,
            )
        }
    }

    suspend fun updateEndpoints(
        id: String,
        primaryUrl: String,
        alternateUrls: List<String>,
        routingMode: RoutingMode,
    ) {
        val normPrimary = normalizeEndpointUrl(primaryUrl)
        val cleanAlts = sanitizeAlternateUrls(normPrimary, alternateUrls)
        updateAccount(id) { current ->
            val resetPin = current.primaryUrl != normPrimary
            current.copy(
                primaryUrl = normPrimary,
                alternateUrls = cleanAlts,
                routingMode = routingMode,
                pinnedInstanceId = if (resetPin) "" else current.pinnedInstanceId,
            )
        }
    }

    suspend fun updateAppearance(id: String, label: String, accentColor: Long) {
        updateAccount(id) {
            it.copy(label = label.trim(), accentColor = accentColor)
        }
    }

    suspend fun updatePinnedInstanceId(id: String, instanceId: String) {
        if (instanceId.isBlank()) return
        updateAccount(id) {
            it.copy(pinnedInstanceId = instanceId)
        }
    }

    suspend fun clearTokens(id: String) {
        updateAccount(id) {
            it.copy(accessToken = "", refreshToken = "", accessExpiresAt = 0L)
        }
    }

    suspend fun removeAccount(id: String) {
        ensureMigrated()
        context.accountsDataStore.edit { prefs ->
            val list = decode(prefs[Keys.accountsJson]).filterNot { it.id == id }
            prefs[Keys.accountsJson] = json.encodeToString(list)
            if (prefs[Keys.activeAccountId] == id) {
                val next = list.firstOrNull { it.isSignedIn }?.id ?: list.firstOrNull()?.id
                if (next == null) prefs.remove(Keys.activeAccountId)
                else prefs[Keys.activeAccountId] = next
            }
        }
        // Clear legacy session if the default account was explicitly removed so
        // it cannot appear again.
        if (id == DEFAULT_ACCOUNT_ID) {
            context.legacySessionDataStore.edit { it.clear() }
        }
    }

    private suspend fun updateAccount(id: String, transform: (DriveAccount) -> DriveAccount) {
        ensureMigrated()
        context.accountsDataStore.edit { prefs ->
            val list = decode(prefs[Keys.accountsJson]).toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx >= 0) {
                list[idx] = transform(list[idx])
                prefs[Keys.accountsJson] = json.encodeToString(list)
            }
        }
    }

    private fun decode(raw: String?): List<DriveAccount> =
        raw?.let {
            runCatching { json.decodeFromString<List<DriveAccount>>(it) }.getOrNull()
        } ?: emptyList()

    companion object {
        const val DEFAULT_ACCOUNT_ID = "default"

        val DRIVE_ACCENTS = listOf(
            0xFF056FEEL, // Azure (brand)
            0xFF02C0FAL, // Cyan
            0xFF10B981L, // Emerald
            0xFF8B5CF6L, // Violet
            0xFFF59E0BL, // Amber
            0xFFF43F5EL, // Rose
        )

        fun newAccountId(): String = UUID.randomUUID().toString()

        internal fun buildMigratedAccount(legacy: Preferences): DriveAccount? {
            val serverUrl = legacy[LegacyKeys.serverUrl].orEmpty()
            val refreshToken = legacy[LegacyKeys.refreshToken].orEmpty()
            if (serverUrl.isBlank() || refreshToken.isBlank()) return null
            val normalized = normalizeEndpointUrl(serverUrl)
            return DriveAccount(
                id = DEFAULT_ACCOUNT_ID,
                label = hostLabel(normalized),
                accentColor = DRIVE_ACCENTS.first(),
                primaryUrl = normalized,
                alternateUrls = emptyList(),
                routingMode = RoutingMode.AUTO,
                accessToken = legacy[LegacyKeys.accessToken].orEmpty(),
                refreshToken = refreshToken,
                accessExpiresAt = legacy[LegacyKeys.accessExpiresAt] ?: 0L,
                userEmail = legacy[LegacyKeys.userEmail].orEmpty(),
                userNick = legacy[LegacyKeys.userNick].orEmpty(),
                userId = legacy[LegacyKeys.userId].orEmpty(),
            )
        }
    }
}
