package org.cloudreve.android.network

import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.RoutingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointRouterTest {

    private val primary = "https://cloud.example.com"
    private val lan = "http://10.0.0.10:5212"
    private val mesh = "http://100.77.51.73:5212"

    private fun account(mode: RoutingMode = RoutingMode.AUTO, alts: List<String> = listOf(lan)): DriveAccount =
        DriveAccount(
            id = "acc-1",
            label = "Home",
            primaryUrl = primary,
            alternateUrls = alts,
            routingMode = mode,
            pinnedInstanceId = "inst-abc",
            refreshToken = "tok",
        )

    @Test
    fun detectsLocalAndMeshHosts() {
        assertTrue(isLocalEndpoint("http://10.0.0.10:5212"))
        assertTrue(isLocalEndpoint("http://192.168.1.5:5212"))
        assertTrue(isLocalEndpoint("http://172.16.4.2:5212"))
        assertTrue(isLocalEndpoint("http://100.77.51.73:5212"))
        assertTrue(isLocalEndpoint("http://127.0.0.1:5212"))
        assertTrue(isLocalEndpoint("http://nas.local:5212"))
        assertFalse(isLocalEndpoint("https://cloud.example.com"))
        assertFalse(isLocalEndpoint("https://172.32.0.1"))
    }

    @Test
    fun rejectsAlternateWithMismatchedInstanceId() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 45, instanceId = "inst-abc", instanceMatched = true),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 2, instanceId = "inst-evil", instanceMatched = false),
        )
        assertEquals(primary, selectBestEndpoint(account(RoutingMode.AUTO), probes, primary, 0L, 60_000L))
        assertEquals(primary, selectBestEndpoint(account(RoutingMode.PREFER_LOCAL), probes, primary, 0L, 60_000L))
    }

    @Test
    fun autoSelectsFasterVerifiedLanOverPublic() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 42, instanceId = "inst-abc", instanceMatched = true),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 4, instanceId = "inst-abc", instanceMatched = true),
        )
        val chosen = selectBestEndpoint(account(RoutingMode.AUTO), probes, primary, 0L, 60_000L)
        assertEquals(lan, chosen)
    }

    @Test
    fun publicOnlyNeverUsesLan() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 80, instanceId = "inst-abc", instanceMatched = true),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 1, instanceId = "inst-abc", instanceMatched = true),
        )
        assertEquals(primary, selectBestEndpoint(account(RoutingMode.PUBLIC_ONLY), probes, primary, 0L, 60_000L))
    }

    @Test
    fun preferLocalPicksFastestVerifiedAlternate() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 10, instanceId = "inst-abc", instanceMatched = true),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 15, instanceId = "inst-abc", instanceMatched = true),
            EndpointProbeResult(url = mesh, isLocal = true, reachable = true, rttMs = 6, instanceId = "inst-abc", instanceMatched = true),
        )
        assertEquals(mesh, selectBestEndpoint(account(RoutingMode.PREFER_LOCAL, listOf(lan, mesh)), probes, primary, 0L, 60_000L))
    }

    @Test
    fun hysteresisAndCooldownPreventFlapping() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 40, instanceMatched = true, throughputBps = 10_000_000L),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 5, instanceMatched = true, throughputBps = 11_000_000L),
        )
        // Only 10% faster (< 20% threshold) -> stay on primary.
        assertEquals(primary, selectBestEndpoint(account(), probes, primary, 0L, 60_000L))

        val muchFaster = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 40, instanceMatched = true, throughputBps = 10_000_000L),
            EndpointProbeResult(url = lan, isLocal = true, reachable = true, rttMs = 5, instanceMatched = true, throughputBps = 25_000_000L),
        )
        // Inside cooldown window -> stay on primary unless forced.
        assertEquals(primary, selectBestEndpoint(account(), muchFaster, primary, 50_000L, 60_000L))
        assertEquals(lan, selectBestEndpoint(account(), muchFaster, primary, 50_000L, 60_000L, force = true))
        // After cooldown -> switch automatically.
        assertEquals(lan, selectBestEndpoint(account(), muchFaster, primary, 20_000L, 60_000L))
    }

    @Test
    fun immediateFailoverIgnoresCooldownWhenCurrentUnreachable() {
        val probes = listOf(
            EndpointProbeResult(url = primary, isLocal = false, reachable = true, rttMs = 50, instanceMatched = true),
            EndpointProbeResult(url = lan, isLocal = true, reachable = false, instanceMatched = false),
        )
        assertEquals(primary, selectBestEndpoint(account(), probes, lan, 59_000L, 60_000L))
    }

    @Test
    fun ewmaIgnoresTinySamplesAndBlendsLargeSamples() {
        assertEquals(null, blendEwmaBps(null, 1024L, 100L))
        val first = blendEwmaBps(null, 1024L * 1024L, 100L)
        assertEquals(10_485_760L, first)
        val blended = blendEwmaBps(first, 2L * 1024L * 1024L, 100L)!!
        assertTrue(blended > first!!)
        assertTrue(blended < 20_971_520L)
    }
}
