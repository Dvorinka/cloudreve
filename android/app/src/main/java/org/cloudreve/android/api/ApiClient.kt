package org.cloudreve.android.api

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import org.cloudreve.android.BuildConfig
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.network.EndpointRouter
import org.cloudreve.android.network.sameOrigin
import org.cloudreve.android.network.urlPort
import retrofit2.Retrofit
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * ApiClient owns the OkHttp/Retrofit wiring for a single [DriveAccount].
 *
 * API requests go through a dynamic routing interceptor that rewrites the
 * placeholder origin (or any configured endpoint of this account) to the
 * currently selected, `instance_id`-verified endpoint from [EndpointRouter].
 * External hosts (e.g. S3/OSS presigned URLs) are never rewritten and never
 * receive the Cloudreve bearer token.
 */
class ApiClient(
    private val accountStore: AccountStore,
    private val router: EndpointRouter,
    val accountId: String,
) {

    /** Lenient decoder shared with callers that unwrap `JsonElement` payloads by hand. */
    val json = sharedJson

    private val refreshMutex = Mutex()
    private val serviceInstance: ApiService by lazy { buildService() }

    suspend fun primaryUrlNow(): String = accountStore.getAccount(accountId)?.primaryUrl.orEmpty()

    suspend fun activeBaseUrlNow(): String {
        val account = accountStore.getAccount(accountId) ?: return "http://localhost"
        val primary = account.primaryUrl.ifEmpty { return "http://localhost" }
        val active = router.activeUrlFor(accountId, primary)
        return if (isSafeToSendToken(active, primary)) active else primary
    }

    /** Alias kept for existing callers; returns the currently selected reachable base URL. */
    suspend fun serverBase(): String = activeBaseUrlNow()

    suspend fun service(): ApiService = serviceInstance

    fun recordTransfer(url: String, bytes: Long, elapsedMs: Long) {
        router.recordTransferSample(accountId, url, bytes, elapsedMs)
    }

    private fun isSafeToSendToken(targetUrl: String, primaryUrl: String): Boolean {
        val uri = runCatching { URI(targetUrl) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return router.isVerifiedEndpointHost(accountId, host, urlPort(targetUrl), primaryUrl)
    }

    private fun isAccountOrigin(requestUrl: okhttp3.HttpUrl, account: DriveAccount?): Boolean {
        if (requestUrl.host.equals(PLACEHOLDER_HOST, ignoreCase = true)) return true
        if (account == null) return false
        val reqOrigin = "${requestUrl.scheme}://${requestUrl.host}:${requestUrl.port}"
        return account.allEndpoints.any { sameOrigin(it, reqOrigin) }
    }

    private fun rewriteRequestToBase(request: Request, targetBaseUrl: String): Request {
        val target = targetBaseUrl.toHttpUrlOrNull() ?: return request
        val baseSegments = target.encodedPathSegments.filter { it.isNotEmpty() }
        val originalUrl = request.url
        val newUrlBuilder = originalUrl.newBuilder()
            .scheme(target.scheme)
            .host(target.host)
            .port(target.port)
        if (baseSegments.isNotEmpty() && originalUrl.host.equals(PLACEHOLDER_HOST, ignoreCase = true)) {
            val origSegments = originalUrl.encodedPathSegments.filter { it.isNotEmpty() }
            newUrlBuilder.encodedPath("/" + (baseSegments + origSegments).joinToString("/"))
        }
        return request.newBuilder().url(newUrlBuilder.build()).build()
    }

    private fun buildService(): ApiService {
        val routingAndAuthInterceptor = Interceptor { chain ->
            val original = chain.request()
            val account = runBlocking { accountStore.getAccount(accountId) }
            val internal = isAccountOrigin(original.url, account)
            val skipAuth = original.header(NO_AUTH_HEADER) != null
            val cleaned = if (skipAuth) original.newBuilder().removeHeader(NO_AUTH_HEADER).build() else original

            if (!internal || account == null || account.primaryUrl.isBlank()) {
                return@Interceptor chain.proceed(cleaned)
            }

            val candidate = router.activeUrlFor(accountId, account.primaryUrl)
            val activeBase = if (isSafeToSendToken(candidate, account.primaryUrl)) candidate else account.primaryUrl
            val routedRequest = rewriteRequestToBase(cleaned, activeBase)

            if (skipAuth) {
                return@Interceptor proceedWithFailover(chain, routedRequest, account.primaryUrl, activeBase, null)
            }

            val token = runBlocking { freshAccessToken(activeBase) }
            var response = proceedWithFailover(chain, routedRequest, account.primaryUrl, activeBase, token)
            if (token.isNotEmpty() && response.isLoginRequired()) {
                val refreshBase = response.request.url.let { "${it.scheme}://${it.host}:${it.port}" }
                val renewed = runBlocking { refresh(refreshBase, staleToken = token) }
                if (renewed != null) {
                    response.close()
                    response = chain.proceed(response.request.withBearer(renewed))
                }
            }
            response
        }

        val logging = HttpLoggingInterceptor().apply {
            level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC
            else HttpLoggingInterceptor.Level.NONE
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .addInterceptor(routingAndAuthInterceptor)
            .addInterceptor(logging)
            .build()

        return Retrofit.Builder()
            .baseUrl("http://$PLACEHOLDER_HOST/")
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ApiService::class.java)
    }

    private fun proceedWithFailover(
        chain: Interceptor.Chain,
        request: Request,
        primaryUrl: String,
        activeBase: String,
        token: String?,
    ): Response {
        val withAuth = if (token != null) request.withBearer(token) else request
        return try {
            chain.proceed(withAuth)
        } catch (e: IOException) {
            val safeMethod = request.method.equals("GET", true) || request.method.equals("HEAD", true)
            if (!safeMethod || sameOrigin(activeBase, primaryUrl)) throw e
            val fallback = router.reportFailure(accountId, activeBase) ?: throw e
            val retryReq = rewriteRequestToBase(request, fallback)
            chain.proceed(if (token != null) retryReq.withBearer(token) else retryReq)
        }
    }

    /** Current access token, refreshed first if it expires within [REFRESH_MARGIN_MS]. */
    private suspend fun freshAccessToken(baseUrl: String): String {
        val account = accountStore.getAccount(accountId) ?: return ""
        val token = account.accessToken
        if (token.isEmpty()) return token
        val expiresAt = account.accessExpiresAt
        if (expiresAt > 0 && expiresAt - System.currentTimeMillis() < REFRESH_MARGIN_MS) {
            return refresh(baseUrl, staleToken = token) ?: token
        }
        return token
    }

    /**
     * Exchanges the refresh token for a new pair. Single-flight per account.
     */
    private suspend fun refresh(baseUrl: String, staleToken: String): String? = refreshMutex.withLock {
        val account = accountStore.getAccount(accountId) ?: return@withLock null
        if (account.accessToken.isNotEmpty() && account.accessToken != staleToken) {
            return@withLock account.accessToken
        }
        if (account.refreshToken.isEmpty()) return@withLock null

        val primary = account.primaryUrl
        val target = if (isSafeToSendToken(baseUrl, primary)) baseUrl else primary
        val resp = runCatching {
            bareService(target).refreshToken(RefreshTokenRequest(account.refreshToken))
        }.getOrNull()
        val body = resp?.body()
        if (resp?.isSuccessful != true || body == null || body.code != 0 || body.data == null) {
            return@withLock null
        }
        val tokens = body.data
        accountStore.updateTokens(
            accountId,
            tokens.accessToken,
            tokens.refreshToken,
            parseExpiresAt(tokens.accessExpires),
        )
        tokens.accessToken
    }

    private fun Request.withBearer(token: String): Request =
        if (token.isEmpty()) this else newBuilder().header("Authorization", "Bearer $token").build()

    private fun Response.isLoginRequired(): Boolean {
        if (!isSuccessful) return code == 401
        val type = header("Content-Type") ?: return false
        if (!type.startsWith("application/json")) return false
        val head = peekBody(256).string()
        return LOGIN_REQUIRED.containsMatchIn(head)
    }

    companion object {
        const val PLACEHOLDER_HOST = "cloudreve.local"
        /** Set on a request to skip the bearer token (stripped before sending). */
        const val NO_AUTH_HEADER = "X-Cloudreve-No-Auth"
        private const val REFRESH_MARGIN_MS = 60_000L
        private val LOGIN_REQUIRED = Regex(""""code"\s*:\s*401\b""")

        val sharedJson: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        /** Retrofit without session/routing interceptors, for pre-login and refresh calls. */
        fun bareService(baseUrl: String): ApiService {
            val normalized = baseUrl.trimEnd('/') + "/"
            val logging = HttpLoggingInterceptor().apply {
                level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC
                else HttpLoggingInterceptor.Level.NONE
            }
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .addInterceptor(logging)
                .build()
            return Retrofit.Builder()
                .baseUrl(normalized)
                .client(client)
                .addConverterFactory(sharedJson.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(ApiService::class.java)
        }

        // OffsetDateTime parses both "...Z" and "+02:00" offsets; unknown -> refresh early.
        fun parseExpiresAt(iso: String): Long = runCatching {
            java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }
}
