package org.cloudreve.android.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReachableUrlTest {

    private val primary = "https://cloud.example.com"
    private val lan = "http://10.0.0.10:5212"

    @Test
    fun rewritesLoopbackUrlToActiveEndpoint() {
        val out = FileRepository.rewriteReachableUrl(
            url = "http://localhost:5212/api/v4/file/content/abc/0/a.bin?sign=xyz",
            primaryUrl = primary,
            activeUrl = lan,
        )
        assertEquals("http://10.0.0.10:5212/api/v4/file/content/abc/0/a.bin?sign=xyz", out)
    }

    @Test
    fun rewritesInternalProxyContentAndThumbFromPrimaryToLan() {
        val content = FileRepository.rewriteReachableUrl(
            url = "https://cloud.example.com/api/v4/file/content/abc/0/a.bin?sign=xyz",
            primaryUrl = primary,
            activeUrl = lan,
        )
        assertEquals("http://10.0.0.10:5212/api/v4/file/content/abc/0/a.bin?sign=xyz", content)

        val thumb = FileRepository.rewriteReachableUrl(
            url = "https://cloud.example.com/api/v4/file/thumb?uri=abc",
            primaryUrl = primary,
            activeUrl = lan,
        )
        assertEquals("http://10.0.0.10:5212/api/v4/file/thumb?uri=abc", thumb)
    }

    @Test
    fun leavesExternalPresignedS3AndCdnUrlsUntouched() {
        val s3 = "https://bucket.s3.amazonaws.com/object?X-Amz-Signature=secret"
        assertEquals(s3, FileRepository.rewriteReachableUrl(s3, primary, lan))

        val foreign = "https://cdn.other.com/api/v4/file/content/abc/0/a.bin?sign=xyz"
        assertEquals(foreign, FileRepository.rewriteReachableUrl(foreign, primary, lan))
    }

    @Test
    fun rewritesShareUrlBackToPrimaryPublicDomain() {
        val shared = FileRepository.rewriteShareUrlToPrimary(
            link = "http://10.0.0.10:5212/s/AbCd123",
            primaryUrl = primary,
            activeUrl = lan,
        )
        assertEquals("https://cloud.example.com/s/AbCd123", shared)

        // External or already-public share links remain untouched.
        assertEquals(
            "https://cloud.example.com/s/AbCd123",
            FileRepository.rewriteShareUrlToPrimary("https://cloud.example.com/s/AbCd123", primary, lan),
        )
    }
}
