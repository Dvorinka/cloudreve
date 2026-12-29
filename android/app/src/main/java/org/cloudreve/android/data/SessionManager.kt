package org.cloudreve.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Ensure a user-entered server address is a usable base URL: bare hosts like
 * `drive.example.com` get `https://`, local/LAN hosts get `http://`,
 * surrounding whitespace and trailing slashes are stripped.
 */
fun normalizeServerUrl(url: String): String = normalizeEndpointUrl(url)

data class PendingOAuth(
    val verifier: String,
    val state: String,
    val serverUrl: String = "",
    val label: String = "",
    val accentColor: Long = AccountStore.DRIVE_ACCENTS.first(),
    val alternateUrls: List<String> = emptyList(),
    val addAccountMode: Boolean = false,
)

/**
 * Compatibility facade over [AccountStore] so existing callers and workers
 * continue to read the active server URL, token pair, and identity while
 * multi-account state lives in [AccountStore].
 */
class SessionManager(
    private val context: Context,
    val accountStore: AccountStore = AccountStore(context),
) {

    private object Keys {
        val pendingOauthVerifier = stringPreferencesKey("pending_oauth_verifier")
        val pendingOauthState = stringPreferencesKey("pending_oauth_state")
        val pendingOauthServer = stringPreferencesKey("pending_oauth_server")
        val pendingOauthLabel = stringPreferencesKey("pending_oauth_label")
        val pendingOauthAccent = androidx.datastore.preferences.core.longPreferencesKey("pending_oauth_accent")
        val pendingOauthAlternates = stringPreferencesKey("pending_oauth_alternates")
        val pendingOauthAddMode = androidx.datastore.preferences.core.booleanPreferencesKey("pending_oauth_add_mode")
    }

    val serverUrl: Flow<String> = accountStore.activeAccount.map { it?.primaryUrl ?: "" }
    val accessToken: Flow<String> = accountStore.activeAccount.map { it?.accessToken ?: "" }
    val userEmail: Flow<String> = accountStore.activeAccount.map { it?.userEmail ?: "" }
    val userNick: Flow<String> = accountStore.activeAccount.map { it?.userNick ?: "" }
    val userId: Flow<String> = accountStore.activeAccount.map { it?.userId ?: "" }
    val isLoggedIn: Flow<Boolean> = accountStore.accounts.map { list ->
        list.any { it.isSignedIn }
    }

    suspend fun ensureMigrated() = accountStore.ensureMigrated()

    suspend fun serverUrlNow(): String = accountStore.activeAccountNow()?.primaryUrl ?: ""
    suspend fun accessTokenNow(): String = accountStore.activeAccountNow()?.accessToken ?: ""
    suspend fun refreshTokenNow(): String = accountStore.activeAccountNow()?.refreshToken ?: ""
    suspend fun accessExpiresAtNow(): Long = accountStore.activeAccountNow()?.accessExpiresAt ?: 0L
    suspend fun userIdNow(): String = accountStore.activeAccountNow()?.userId ?: ""

    suspend fun saveServerUrl(url: String) {
        val normalized = normalizeServerUrl(url)
        val active = accountStore.activeAccountNow()
        if (active != null) {
            accountStore.updateEndpoints(active.id, normalized, active.alternateUrls, active.routingMode)
        } else {
            accountStore.upsertAccount(
                DriveAccount(
                    id = AccountStore.DEFAULT_ACCOUNT_ID,
                    label = hostLabel(normalized),
                    primaryUrl = normalized,
                ),
                makeActive = true,
            )
        }
    }

    suspend fun savePendingOAuth(
        verifier: String,
        state: String,
        serverUrl: String = "",
        label: String = "",
        accentColor: Long = AccountStore.DRIVE_ACCENTS.first(),
        alternateUrls: List<String> = emptyList(),
        addAccountMode: Boolean = false,
    ) {
        context.legacySessionDataStore.edit {
            it[Keys.pendingOauthVerifier] = verifier
            it[Keys.pendingOauthState] = state
            it[Keys.pendingOauthServer] = normalizeServerUrl(serverUrl)
            it[Keys.pendingOauthLabel] = label.trim()
            it[Keys.pendingOauthAccent] = accentColor
            it[Keys.pendingOauthAlternates] = alternateUrls.joinToString("\n")
            it[Keys.pendingOauthAddMode] = addAccountMode
        }
    }

    /** Returns the pending OAuth challenge once, then clears it. */
    suspend fun takePendingOAuthDetails(): PendingOAuth? {
        val prefs = context.legacySessionDataStore.data.first()
        val verifier = prefs[Keys.pendingOauthVerifier]
        val state = prefs[Keys.pendingOauthState]
        if (verifier.isNullOrEmpty() || state.isNullOrEmpty()) return null
        val details = PendingOAuth(
            verifier = verifier,
            state = state,
            serverUrl = prefs[Keys.pendingOauthServer].orEmpty(),
            label = prefs[Keys.pendingOauthLabel].orEmpty(),
            accentColor = prefs[Keys.pendingOauthAccent] ?: AccountStore.DRIVE_ACCENTS.first(),
            alternateUrls = prefs[Keys.pendingOauthAlternates]
                .orEmpty()
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() },
            addAccountMode = prefs[Keys.pendingOauthAddMode] ?: false,
        )
        context.legacySessionDataStore.edit {
            it.remove(Keys.pendingOauthVerifier)
            it.remove(Keys.pendingOauthState)
            it.remove(Keys.pendingOauthServer)
            it.remove(Keys.pendingOauthLabel)
            it.remove(Keys.pendingOauthAccent)
            it.remove(Keys.pendingOauthAlternates)
            it.remove(Keys.pendingOauthAddMode)
        }
        return details
    }

    suspend fun takePendingOAuth(): Pair<String, String>? =
        takePendingOAuthDetails()?.let { it.verifier to it.state }

    suspend fun saveSession(
        accessToken: String,
        refreshToken: String,
        accessExpiresAt: Long,
        email: String,
        nick: String,
        userId: String = "",
    ) {
        val active = accountStore.activeAccountNow() ?: DriveAccount(
            id = AccountStore.DEFAULT_ACCOUNT_ID,
            primaryUrl = "",
        )
        accountStore.upsertAccount(
            active.copy(
                accessToken = accessToken,
                refreshToken = refreshToken,
                accessExpiresAt = accessExpiresAt,
                userEmail = email,
                userNick = nick,
                userId = userId,
            ),
            makeActive = true,
        )
    }

    suspend fun saveTokens(accessToken: String, refreshToken: String, accessExpiresAt: Long) {
        val id = accountStore.activeAccountIdNow() ?: return
        accountStore.updateTokens(id, accessToken, refreshToken, accessExpiresAt)
    }

    suspend fun clear() {
        val id = accountStore.activeAccountIdNow()
        if (id != null) {
            accountStore.removeAccount(id)
        }
        context.legacySessionDataStore.edit { it.clear() }
    }

    /**
     * Session expiry (401 from the server): drops tokens and identity for the
     * active account while keeping URL/email so re-login stays on that server.
     */
    suspend fun clearSession() {
        val id = accountStore.activeAccountIdNow() ?: return
        accountStore.clearTokens(id)
    }
}
