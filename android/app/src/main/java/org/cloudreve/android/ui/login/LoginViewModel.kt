package org.cloudreve.android.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import org.cloudreve.android.api.ApiClient
import org.cloudreve.android.api.LoginResponse
import org.cloudreve.android.api.OtpLoginRequest
import org.cloudreve.android.api.PasswordLoginRequest
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.RoutingMode
import org.cloudreve.android.data.SessionManager
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.data.normalizeEndpointUrl
import org.cloudreve.android.data.sanitizeAlternateUrls
import org.cloudreve.android.network.EndpointRouter
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class LoginUiState(
    val serverUrl: String = "",
    val alternateUrl: String = "",
    val label: String = "",
    val accentColor: Long = AccountStore.DRIVE_ACCENTS.first(),
    val email: String = "",
    val password: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val loggedIn: Boolean = false,
    val twoFactorSessionId: String? = null,
    val otp: String = "",
    val addAccountMode: Boolean = false,
)

class LoginViewModel(
    private val session: SessionManager,
    private val api: ApiClient,
    private val accountStore: AccountStore = session.accountStore,
    private val endpointRouter: EndpointRouter? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state

    fun configureAddAccountMode(enabled: Boolean) {
        if (_state.value.addAccountMode == enabled) return
        val nextAccent = if (enabled) {
            AccountStore.DRIVE_ACCENTS[1]
        } else {
            AccountStore.DRIVE_ACCENTS.first()
        }
        _state.value = _state.value.copy(addAccountMode = enabled, accentColor = nextAccent)
    }

    fun onServerUrlChange(v: String) {
        _state.value = _state.value.copy(serverUrl = v, error = null)
    }

    fun onAlternateUrlChange(v: String) {
        _state.value = _state.value.copy(alternateUrl = v, error = null)
    }

    fun onLabelChange(v: String) {
        _state.value = _state.value.copy(label = v, error = null)
    }

    fun onAccentColorChange(color: Long) {
        _state.value = _state.value.copy(accentColor = color)
    }

    fun onEmailChange(v: String) {
        _state.value = _state.value.copy(email = v, error = null)
    }

    fun onPasswordChange(v: String) {
        _state.value = _state.value.copy(password = v, error = null)
    }

    fun onOtpChange(v: String) {
        _state.value = _state.value.copy(otp = v.filter(Char::isDigit).take(6), error = null)
    }

    fun cancelTwoFactor() {
        _state.value = _state.value.copy(twoFactorSessionId = null, otp = "", error = null)
    }

    fun login() {
        val s = _state.value
        if (s.serverUrl.isBlank() || s.email.isBlank() || s.password.isBlank()) {
            _state.value = s.copy(error = "Fill in server, email and password")
            return
        }
        _state.value = s.copy(loading = true, error = null)
        val serverUrl = normalizeEndpointUrl(s.serverUrl)
        viewModelScope.launch {
            try {
                val resp = ApiClient.bareService(serverUrl).login(PasswordLoginRequest(s.email, s.password))
                val body = resp.body()
                if (!resp.isSuccessful || body == null || body.data == null) {
                    throw Exception(body?.msg ?: "Login failed (HTTP ${resp.code()})")
                }
                when (body.code) {
                    CODE_NOT_FULLY_SUCCESS -> {
                        val sessionId = (body.data as? JsonPrimitive)?.content
                            ?: throw Exception("Server requested 2FA without a session id")
                        _state.value = _state.value.copy(loading = false, twoFactorSessionId = sessionId, otp = "")
                    }
                    0 -> completeLogin(
                        serverUrl = serverUrl,
                        login = ApiClient.sharedJson.decodeFromJsonElement(LoginResponse.serializer(), body.data),
                    )
                    else -> throw Exception(body.msg.ifBlank { "Login failed" })
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = describe(e))
            }
        }
    }

    private fun describe(e: Exception): String = when {
        e is javax.net.ssl.SSLException || e.message?.contains("TLS", ignoreCase = true) == true ->
            "Couldn't make a secure connection. If the server uses plain HTTP, start the address with http://"
        e is java.net.UnknownHostException -> "Server not found. Check the address."
        e is java.net.ConnectException -> "Couldn't reach the server. Is it online?"
        e is java.net.SocketTimeoutException -> "The server took too long to respond."
        else -> e.message ?: "Login failed"
    }

    fun verify2FA() {
        val s = _state.value
        val sessionId = s.twoFactorSessionId ?: return
        if (s.otp.length != 6) {
            _state.value = s.copy(error = "Enter the 6-digit code from your authenticator app")
            return
        }
        val serverUrl = normalizeEndpointUrl(s.serverUrl)
        _state.value = s.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val resp = ApiClient.bareService(serverUrl).verify2FA(OtpLoginRequest(otp = s.otp, sessionId = sessionId))
                val body = resp.body()
                if (!resp.isSuccessful || body == null || body.code != 0 || body.data == null) {
                    val expired = body?.code == CODE_NOT_FOUND
                    _state.value = _state.value.copy(
                        loading = false,
                        twoFactorSessionId = if (expired) null else sessionId,
                        otp = "",
                        error = if (expired) "Sign-in timed out, please enter your password again"
                        else body?.msg?.ifBlank { null } ?: "Incorrect code (HTTP ${resp.code()})",
                    )
                    return@launch
                }
                completeLogin(serverUrl = serverUrl, login = body.data)
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, otp = "", error = e.message ?: "Verification failed")
            }
        }
    }

    private suspend fun completeLogin(serverUrl: String, login: LoginResponse) {
        val s = _state.value
        val basic = runCatching {
            endpointRouter?.fetchBasicConfig(serverUrl)
                ?: ApiClient.bareService(serverUrl).basicSiteConfig().body()?.data
        }.getOrNull()
        val alts = sanitizeAlternateUrls(
            primaryUrl = serverUrl,
            rawAlternates = listOfNotNull(s.alternateUrl.takeIf { it.isNotBlank() }),
        )
        val existing = accountStore.accountsNow()
        val accountId = if (s.addAccountMode && existing.isNotEmpty()) {
            AccountStore.newAccountId()
        } else {
            existing.firstOrNull { it.primaryUrl.equals(serverUrl, ignoreCase = true) }?.id
                ?: AccountStore.DEFAULT_ACCOUNT_ID
        }
        val resolvedLabel = s.label.trim()
            .ifBlank { basic?.title?.trim().orEmpty() }
            .ifBlank { hostLabel(serverUrl) }
        val account = DriveAccount(
            id = accountId,
            label = resolvedLabel,
            accentColor = s.accentColor,
            primaryUrl = serverUrl,
            alternateUrls = alts,
            routingMode = RoutingMode.AUTO,
            pinnedInstanceId = basic?.instanceId.orEmpty(),
            accessToken = login.token.accessToken,
            refreshToken = login.token.refreshToken,
            accessExpiresAt = ApiClient.parseExpiresAt(login.token.accessExpires),
            userEmail = login.user.email,
            userNick = login.user.nickname,
            userId = login.user.id,
        )
        accountStore.upsertAccount(account, makeActive = true)
        endpointRouter?.probeAccount(account, force = true)
        _state.value = _state.value.copy(loading = false, loggedIn = true, twoFactorSessionId = null, otp = "")
    }

    fun startOAuth(): String? {
        val s = _state.value
        if (s.serverUrl.isBlank()) {
            _state.value = s.copy(error = "Enter the server URL first")
            return null
        }
        val serverUrl = normalizeEndpointUrl(s.serverUrl)
        val alts = sanitizeAlternateUrls(
            primaryUrl = serverUrl,
            rawAlternates = listOfNotNull(s.alternateUrl.takeIf { it.isNotBlank() }),
        )
        val verifier = randomBase64Url(48)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomBase64Url(24)
        viewModelScope.launch {
            session.savePendingOAuth(
                verifier = verifier,
                state = state,
                serverUrl = serverUrl,
                label = s.label,
                accentColor = s.accentColor,
                alternateUrls = alts,
                addAccountMode = s.addAccountMode,
            )
        }
        val enc: (String) -> String = { URLEncoder.encode(it, "UTF-8") }
        return "${serverUrl.trimEnd('/')}/session/authorize" +
            "?response_type=code&client_id=${enc(OAUTH_CLIENT_ID)}" +
            "&redirect_uri=${enc(OAUTH_REDIRECT)}&state=${enc(state)}" +
            "&scope=${enc(OAUTH_SCOPES)}&code_challenge=${enc(challenge)}" +
            "&code_challenge_method=S256"
    }

    fun completeOAuth(code: String, state: String) {
        _state.value = _state.value.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val pending = session.takePendingOAuthDetails()
                    ?: throw Exception("No pending sign-in - start again")
                if (pending.state != state) {
                    throw Exception("OAuth state mismatch")
                }
                val serverUrl = pending.serverUrl.ifBlank { session.serverUrlNow() }
                if (serverUrl.isBlank()) {
                    throw Exception("Missing server address")
                }
                val bare = ApiClient.bareService(serverUrl)
                val resp = bare.oauthToken(
                    clientId = OAUTH_CLIENT_ID,
                    grantType = "authorization_code",
                    code = code,
                    redirectUri = OAUTH_REDIRECT,
                    codeVerifier = pending.verifier,
                )
                val token = resp.body()
                if (!resp.isSuccessful || token == null || token.accessToken.isEmpty()) {
                    throw Exception("Token exchange failed (HTTP ${resp.code()})")
                }
                val info = runCatching {
                    bare.oauthUserInfo("Bearer ${token.accessToken}").body()
                }.getOrNull()
                val basic = runCatching {
                    endpointRouter?.fetchBasicConfig(serverUrl) ?: bare.basicSiteConfig().body()?.data
                }.getOrNull()
                val existing = accountStore.accountsNow()
                val accountId = if (pending.addAccountMode && existing.isNotEmpty()) {
                    AccountStore.newAccountId()
                } else {
                    existing.firstOrNull { it.primaryUrl.equals(serverUrl, ignoreCase = true) }?.id
                        ?: AccountStore.DEFAULT_ACCOUNT_ID
                }
                val label = pending.label.trim()
                    .ifBlank { basic?.title?.trim().orEmpty() }
                    .ifBlank { hostLabel(serverUrl) }
                val account = DriveAccount(
                    id = accountId,
                    label = label,
                    accentColor = pending.accentColor,
                    primaryUrl = serverUrl,
                    alternateUrls = sanitizeAlternateUrls(serverUrl, pending.alternateUrls),
                    routingMode = RoutingMode.AUTO,
                    pinnedInstanceId = basic?.instanceId.orEmpty(),
                    accessToken = token.accessToken,
                    refreshToken = token.refreshToken,
                    accessExpiresAt = if (token.expiresIn > 0) {
                        System.currentTimeMillis() + token.expiresIn * 1000
                    } else 0L,
                    userEmail = info?.email.orEmpty(),
                    userNick = info?.name?.ifEmpty { info.preferredUsername }.orEmpty(),
                    userId = info?.sub.orEmpty(),
                )
                accountStore.upsertAccount(account, makeActive = true)
                endpointRouter?.probeAccount(account, force = true)
                _state.value = _state.value.copy(loading = false, loggedIn = true)
            } catch (e: Exception) {
                _state.value = _state.value.copy(loading = false, error = e.message ?: "Sign-in failed")
            }
        }
    }

    private fun randomBase64Url(bytes: Int): String =
        base64Url(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    private fun base64Url(data: ByteArray): String =
        android.util.Base64.encodeToString(
            data,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP,
        ).trim()

    companion object {
        private const val CODE_NOT_FULLY_SUCCESS = 203
        private const val CODE_NOT_FOUND = 404
        private const val OAUTH_CLIENT_ID = "393a1839-f52e-498e-9972-e77cc2241eee"
        private const val OAUTH_REDIRECT = "/callback/desktop"
        private const val OAUTH_SCOPES =
            "profile email openid offline_access UserInfo.Write Workflow.Write Files.Write Shares.Write"
    }
}
