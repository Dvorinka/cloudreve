package org.cloudreve.android.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.cloudreve.android.api.ApiResponse
import org.cloudreve.android.api.BasicSiteConfig
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.RoutingMode
import org.cloudreve.android.data.isLikelyLocalHost
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class EndpointProbeResult(
    val url: String,
    val isLocal: Boolean,
    val reachable: Boolean,
    val rttMs: Long? = null,
    val instanceId: String = "",
    val instanceMatched: Boolean = false,
    val siteTitle: String = "",
    val throughputBps: Long? = null,
    val error: String? = null,
)

data class RouteState(
    val accountId: String,
    val primaryUrl: String,
    val activeUrl: String,
    val isLocalActive: Boolean,
    val activeRttMs: Long? = null,
    val activeThroughputBps: Long? = null,
    val probes: List<EndpointProbeResult> = emptyList(),
    val lastProbedAt: Long = 0L,
    val lastSwitchedAt: Long = 0L,
    val probing: Boolean = false,
) {
    val routeBadge: String
        get() = if (isLocalActive) "LAN" else "Public"

    val routeSummary: String
        get() {
            val rtt = activeRttMs?.let { " ${it}ms" }.orEmpty()
            return "$routeBadge$rtt"
        }
}

/**
 * Pure predicate returning true for LAN/loopback/mesh/mDNS URLs.
 */
fun isLocalEndpoint(url: String): Boolean {
    val host = runCatching { URI(url).host }.getOrNull() ?: return false
    return isLikelyLocalHost(host)
}

/**
 * Normalized origin comparator (scheme + lowercase host + effective port).
 */
fun urlPort(url: String): Int {
    val uri = runCatching { URI(url) }.getOrNull() ?: return -1
    if (uri.port > 0) return uri.port
    return when (uri.scheme?.lowercase()) {
        "https" -> 443
        "http" -> 80
        else -> -1
    }
}

fun sameOrigin(a: String, b: String): Boolean {
    val ua = runCatching { URI(a) }.getOrNull() ?: return false
    val ub = runCatching { URI(b) }.getOrNull() ?: return false
    return ua.scheme.equals(ub.scheme, ignoreCase = true) &&
        ua.host.equals(ub.host, ignoreCase = true) &&
        urlPort(a) == urlPort(b)
}

const val SWITCH_COOLDOWN_MS = 30_000L
private const val SPEED_IMPROVEMENT_FACTOR = 1.20
private const val RTT_IMPROVEMENT_FACTOR = 0.80
private const val LOCAL_RTT_TOLERANCE = 1.15
private const val MIN_SAMPLE_BYTES = 64L * 1024L
private const val MIN_SAMPLE_MS = 50L
private const val EWMA_ALPHA = 0.35

/**
 * Pure endpoint selector applying routing mode, strict `instance_id` match
 * filtering, EWMA throughput comparison, RTT fallback with local preference,
 * and hysteresis/cooldown to avoid flapping during active transfers.
 */
fun selectBestEndpoint(
    account: DriveAccount,
    probes: List<EndpointProbeResult>,
    currentActiveUrl: String?,
    lastSwitchedAt: Long,
    nowMs: Long,
    force: Boolean = false,
): String {
    if (account.routingMode == RoutingMode.PUBLIC_ONLY || account.alternateUrls.isEmpty()) {
        return account.primaryUrl
    }

    val eligible = probes.filter { it.reachable && it.instanceMatched }
    if (eligible.isEmpty()) {
        return account.primaryUrl
    }

    if (account.routingMode == RoutingMode.PREFER_LOCAL) {
        val localEligible = eligible.filter { it.url != account.primaryUrl }
        val localBest = bestByScore(localEligible)
        return localBest?.url ?: account.primaryUrl
    }

    val best = bestByScore(eligible) ?: return account.primaryUrl
    val current = currentActiveUrl?.let { cur -> eligible.firstOrNull { it.url == cur } }
        ?: return best.url // current missing/unreachable -> immediate failover

    if (best.url == current.url) return current.url

    val cooldownElapsed = force || (nowMs - lastSwitchedAt) >= SWITCH_COOLDOWN_MS
    if (!cooldownElapsed) return current.url

    val curBps = current.throughputBps
    val bestBps = best.throughputBps
    if (curBps != null && bestBps != null && curBps > 0 && bestBps > 0) {
        return if (bestBps.toDouble() >= curBps.toDouble() * SPEED_IMPROVEMENT_FACTOR) {
            best.url
        } else {
            current.url
        }
    }

    val curRtt = current.rttMs ?: Long.MAX_VALUE
    val bestRtt = best.rttMs ?: Long.MAX_VALUE
    // Prefer newly reachable LAN endpoint over public when latency is close or better.
    if (!current.isLocal && best.isLocal && bestRtt.toDouble() <= curRtt.toDouble() * LOCAL_RTT_TOLERANCE) {
        return best.url
    }
    if (bestRtt.toDouble() <= curRtt.toDouble() * RTT_IMPROVEMENT_FACTOR) {
        return best.url
    }
    return current.url
}

private fun bestByScore(candidates: List<EndpointProbeResult>): EndpointProbeResult? {
    if (candidates.isEmpty()) return null
    val withSpeed = candidates.filter { (it.throughputBps ?: 0L) > 0L }
    if (withSpeed.size == candidates.size) {
        return withSpeed.maxByOrNull { it.throughputBps ?: 0L }
    }
    return candidates.minWithOrNull(
        compareBy<EndpointProbeResult>(
            {
                val rtt = it.rttMs ?: Long.MAX_VALUE
                if (it.isLocal) (rtt * 0.85).toLong() else rtt
            },
            { if (it.isLocal) 0 else 1 },
        ),
    )
}

fun blendEwmaBps(previousBps: Long?, bytes: Long, elapsedMs: Long): Long? {
    if (bytes < MIN_SAMPLE_BYTES || elapsedMs < MIN_SAMPLE_MS) return previousBps
    val sampleBps = (bytes.toDouble() * 1000.0 / elapsedMs.toDouble()).toLong().coerceAtLeast(1L)
    if (previousBps == null || previousBps <= 0L) return sampleBps
    return (previousBps.toDouble() * (1.0 - EWMA_ALPHA) + sampleBps.toDouble() * EWMA_ALPHA).toLong()
}

/**
 * Coordinates endpoint probing, `instance_id` pinning, passive throughput
 * tracking, automatic failover, and network-change re-probing across all
 * connected Cloudreve accounts.
 */
class EndpointRouter(
    private val context: Context,
    private val accountStore: AccountStore,
    private val scope: CoroutineScope,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val _routes = MutableStateFlow<Map<String, RouteState>>(emptyMap())
    val routes: StateFlow<Map<String, RouteState>> = _routes

    private val throughputEwma = ConcurrentHashMap<String, Long>()
    private val verifiedAltOrigins = ConcurrentHashMap<String, MutableSet<String>>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var debounceJob: Job? = null
    private var lastTransportSignature: String = ""

    private val localProbeClient = OkHttpClient.Builder()
        .connectTimeout(900, TimeUnit.MILLISECONDS)
        .readTimeout(900, TimeUnit.MILLISECONDS)
        .callTimeout(1500, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .build()

    private val publicProbeClient = OkHttpClient.Builder()
        .connectTimeout(3000, TimeUnit.MILLISECONDS)
        .readTimeout(3000, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .build()

    fun activeUrlFor(accountId: String, fallbackPrimary: String): String {
        val state = _routes.value[accountId]
        return state?.activeUrl?.takeIf { it.isNotBlank() } ?: fallbackPrimary
    }

    /**
     * Security boundary: Bearer tokens are only allowed on `primaryUrl` or an
     * alternate origin that passed `instance_id` verification.
     */
    fun isVerifiedEndpointHost(accountId: String, host: String, port: Int, primaryUrl: String): Boolean {
        val primary = runCatching { URI(primaryUrl) }.getOrNull()
        if (primary != null && primary.host.equals(host, ignoreCase = true) && urlPort(primaryUrl) == port) {
            return true
        }
        val verified = verifiedAltOrigins[accountId] ?: return false
        return verified.any { origin ->
            val uri = runCatching { URI(origin) }.getOrNull() ?: return@any false
            uri.host.equals(host, ignoreCase = true) && urlPort(origin) == port
        }
    }

    fun startNetworkMonitoring() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleProbe("available")
            }

            override fun onLost(network: Network) {
                scheduleProbe("lost")
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val sig = buildString {
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) append("W")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) append("C")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) append("E")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) append("V")
                }
                if (sig != lastTransportSignature) {
                    lastTransportSignature = sig
                    scheduleProbe("cap:$sig")
                }
            }
        }
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }
        scope.launch { probeAll(force = true) }
    }

    fun stopNetworkMonitoring() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        networkCallback?.let { runCatching { cm?.unregisterNetworkCallback(it) } }
        networkCallback = null
        debounceJob?.cancel()
    }

    private fun scheduleProbe(@Suppress("UNUSED_PARAMETER") reason: String) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(1500L)
            probeAll(force = false)
        }
    }

    suspend fun probeAll(force: Boolean = false) {
        val accounts = runCatching { accountStore.accountsNow() }.getOrDefault(emptyList())
        accounts.forEach { account ->
            if (account.primaryUrl.isNotEmpty()) {
                probeAccount(account, force = force)
            }
        }
    }

    suspend fun probeAccountById(accountId: String, force: Boolean = true): RouteState? {
        val account = accountStore.getAccount(accountId) ?: return null
        return probeAccount(account, force = force)
    }

    suspend fun probeAccount(account: DriveAccount, force: Boolean = false): RouteState =
        withContext(Dispatchers.IO) {
            val previous = _routes.value[account.id]
            _routes.value = _routes.value + (
                account.id to (
                    previous?.copy(probing = true) ?: RouteState(
                        accountId = account.id,
                        primaryUrl = account.primaryUrl,
                        activeUrl = account.primaryUrl,
                        isLocalActive = isLocalEndpoint(account.primaryUrl),
                        probing = true,
                    )
                    )
                )

            val endpoints = account.allEndpoints
            val rawResults = coroutineScope {
                endpoints.map { url ->
                    async { probeSingle(account.id, url) }
                }.awaitAll()
            }

            // Determine authoritative pinned instance_id.
            var expectedInstanceId = account.pinnedInstanceId
            val primaryRaw = rawResults.firstOrNull { it.url == account.primaryUrl }
            if (expectedInstanceId.isBlank() && primaryRaw != null && primaryRaw.reachable && primaryRaw.instanceId.isNotBlank()) {
                expectedInstanceId = primaryRaw.instanceId
                accountStore.updatePinnedInstanceId(account.id, expectedInstanceId)
            }

            // Enforce instance_id pinning on every alternate URL.
            val verifiedAlts = mutableSetOf<String>()
            val validated = rawResults.map { res ->
                val isPrimary = res.url == account.primaryUrl
                when {
                    !res.reachable -> res.copy(instanceMatched = false)
                    isPrimary -> {
                        val matched = expectedInstanceId.isBlank() || res.instanceId.isBlank() || res.instanceId == expectedInstanceId
                        res.copy(
                            instanceMatched = matched,
                            error = if (matched) null else "Different server instance_id",
                        )
                    }
                    expectedInstanceId.isBlank() -> {
                        res.copy(
                            instanceMatched = false,
                            error = "Primary server unreachable; cannot pin instance_id",
                        )
                    }
                    res.instanceId == expectedInstanceId -> {
                        verifiedAlts.add(res.url)
                        res.copy(instanceMatched = true, error = null)
                    }
                    else -> {
                        res.copy(
                            instanceMatched = false,
                            error = "Different server instance_id",
                        )
                    }
                }
            }
            verifiedAltOrigins[account.id] = verifiedAlts

            val now = System.currentTimeMillis()
            val prevActive = previous?.activeUrl
            val prevSwitchedAt = previous?.lastSwitchedAt ?: 0L
            val chosen = selectBestEndpoint(
                account = account,
                probes = validated,
                currentActiveUrl = prevActive,
                lastSwitchedAt = prevSwitchedAt,
                nowMs = now,
                force = force,
            )
            val switchedAt = if (chosen != prevActive) now else prevSwitchedAt
            val chosenProbe = validated.firstOrNull { it.url == chosen }

            val state = RouteState(
                accountId = account.id,
                primaryUrl = account.primaryUrl,
                activeUrl = chosen,
                isLocalActive = chosen != account.primaryUrl && isLocalEndpoint(chosen),
                activeRttMs = chosenProbe?.rttMs,
                activeThroughputBps = chosenProbe?.throughputBps,
                probes = validated,
                lastProbedAt = now,
                lastSwitchedAt = switchedAt,
                probing = false,
            )
            _routes.value = _routes.value + (account.id to state)
            state
        }

    private fun probeSingle(accountId: String, url: String): EndpointProbeResult {
        val local = isLocalEndpoint(url)
        val client = if (local) localProbeClient else publicProbeClient
        val request = Request.Builder()
            .url("${url.trimEnd('/')}/api/v4/site/config/basic")
            .get()
            .build()
        val start = SystemClock.elapsedRealtime()
        return try {
            client.newCall(request).execute().use { resp ->
                val rtt = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return EndpointProbeResult(
                        url = url,
                        isLocal = local,
                        reachable = false,
                        rttMs = rtt,
                        throughputBps = throughputEwma[ewmaKey(accountId, url)],
                        error = "HTTP ${resp.code}",
                    )
                }
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching {
                    json.decodeFromString(ApiResponse.serializer(BasicSiteConfig.serializer()), raw)
                }.getOrNull()
                if (parsed == null || parsed.code != 0 || parsed.data == null) {
                    return EndpointProbeResult(
                        url = url,
                        isLocal = local,
                        reachable = false,
                        rttMs = rtt,
                        throughputBps = throughputEwma[ewmaKey(accountId, url)],
                        error = "Not a Cloudreve API",
                    )
                }
                EndpointProbeResult(
                    url = url,
                    isLocal = local,
                    reachable = true,
                    rttMs = rtt,
                    instanceId = parsed.data.instanceId,
                    siteTitle = parsed.data.title,
                    throughputBps = throughputEwma[ewmaKey(accountId, url)],
                )
            }
        } catch (e: Exception) {
            EndpointProbeResult(
                url = url,
                isLocal = local,
                reachable = false,
                throughputBps = throughputEwma[ewmaKey(accountId, url)],
                error = e.message ?: "Unreachable",
            )
        }
    }

    /** Records passive transfer throughput to inform future route selection. */
    fun recordTransferSample(accountId: String, url: String, bytes: Long, elapsedMs: Long) {
        val origin = runCatching {
            val u = URI(url)
            val port = if (u.port > 0) ":${u.port}" else ""
            "${u.scheme}://${u.host}$port"
        }.getOrNull() ?: return
        val key = ewmaKey(accountId, origin)
        val updated = blendEwmaBps(throughputEwma[key], bytes, elapsedMs) ?: return
        throughputEwma[key] = updated
        val current = _routes.value[accountId] ?: return
        val probes = current.probes.map { p ->
            if (sameOrigin(p.url, origin)) p.copy(throughputBps = updated) else p
        }
        val activeBps = if (sameOrigin(current.activeUrl, origin)) updated else current.activeThroughputBps
        _routes.value = _routes.value + (
            accountId to current.copy(probes = probes, activeThroughputBps = activeBps)
            )
    }

    /**
     * Marks [failedUrl] unreachable and immediately fails over to the best
     * remaining verified endpoint (typically `primaryUrl`).
     */
    fun reportFailure(accountId: String, failedUrl: String): String? {
        val current = _routes.value[accountId] ?: return null
        val updatedProbes = current.probes.map { p ->
            if (sameOrigin(p.url, failedUrl)) p.copy(reachable = false, error = "Connection lost") else p
        }
        val fallback = updatedProbes
            .filter { it.reachable && it.instanceMatched && !sameOrigin(it.url, failedUrl) }
            .minByOrNull { if (it.url == current.primaryUrl) 0L else (it.rttMs ?: Long.MAX_VALUE) }
            ?.url
            ?: current.primaryUrl
        if (sameOrigin(fallback, failedUrl)) return null
        verifiedAltOrigins[accountId]?.removeIf { sameOrigin(it, failedUrl) }
        val fallbackProbe = updatedProbes.firstOrNull { sameOrigin(it.url, fallback) }
        val now = System.currentTimeMillis()
        _routes.value = _routes.value + (
            accountId to current.copy(
                activeUrl = fallback,
                isLocalActive = fallback != current.primaryUrl && isLocalEndpoint(fallback),
                activeRttMs = fallbackProbe?.rttMs,
                activeThroughputBps = fallbackProbe?.throughputBps,
                probes = updatedProbes,
                lastSwitchedAt = now,
            )
            )
        return fallback
    }

    /** Fetches unauthenticated basic config from any endpoint (used during login). */
    suspend fun fetchBasicConfig(baseUrl: String): BasicSiteConfig? = withContext(Dispatchers.IO) {
        val res = probeSingle("_probe", baseUrl.trimEnd('/'))
        if (res.reachable) BasicSiteConfig(instanceId = res.instanceId, title = res.siteTitle) else null
    }

    private fun ewmaKey(accountId: String, url: String): String =
        "$accountId|${url.trimEnd('/').lowercase()}"
}
