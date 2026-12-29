package org.cloudreve.android.data

import org.cloudreve.android.api.ShareItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareContractTest {
    @Test
    fun resolvesAccessModeLabels() {
        assertEquals("Drop-box", ShareItem(uploadOnly = true).accessModeLabel)
        assertEquals("Edit", ShareItem(allowEdit = true, allowUpload = true).accessModeLabel)
        assertEquals("Upload", ShareItem(allowUpload = true).accessModeLabel)
        assertEquals("Preview only", ShareItem(previewOnly = true).accessModeLabel)
        assertEquals("View & download", ShareItem().accessModeLabel)
    }

    @Test
    fun detectsEffectiveExpiry() {
        assertTrue(ShareItem(expired = true).isEffectivelyExpired)
        assertTrue(ShareItem(remainDownloads = 0).isEffectivelyExpired)
        assertTrue(ShareItem(expires = "2020-01-01T00:00:00Z").isEffectivelyExpired)
        assertFalse(ShareItem(expires = "2099-01-01T00:00:00Z", remainDownloads = 5).isEffectivelyExpired)
    }

    @Test
    fun rewritesShareUrlFromLanBackToPublicPrimary() {
        val rewritten = FileRepository.rewriteShareUrlToPrimary(
            link = "http://10.0.0.182:5212/s/abc123/pw",
            primaryUrl = "https://cloud.example.com",
            activeUrl = "http://10.0.0.182:5212",
        )
        assertEquals("https://cloud.example.com/s/abc123/pw", rewritten)
    }
}
