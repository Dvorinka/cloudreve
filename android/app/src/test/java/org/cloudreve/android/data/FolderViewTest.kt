package org.cloudreve.android.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.cloudreve.android.api.FolderView
import org.cloudreve.android.api.ListFileResponse
import org.cloudreve.android.api.PatchViewRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderViewTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun readsGalleryAndSortWithoutNeedingWebColumns() {
        val listing = json.decodeFromString<ListFileResponse>(
            """{"view_sync":true,"view":{"view":"gallery","order":"updated_at","order_direction":"desc","columns":[{"type":3}]}}""",
        )
        assertTrue(listing.viewSync)
        val view = requireNotNull(listing.view).preferences()
        assertEquals(ViewMode.GALLERY, view.mode)
        assertEquals(SortOrder(SortBy.UPDATED, false), view.sort)
    }

    @Test
    fun requiresExplicitCapabilityEvenWithLegacyView() {
        val listing = json.decodeFromString<ListFileResponse>("""{"view":{"view":"list"}}""")
        assertFalse(listing.viewSync)
        assertEquals(SortOrder(), requireNotNull(listing.view).preferences().sort)
    }

    @Test
    fun sendsOnlyRequestedFields() {
        val request = PatchViewRequest("cloudreve://my/", FolderView(order = "size", direction = "asc"))
        assertEquals(
            """{"uri":"cloudreve://my/","fields":{"order":"size","order_direction":"asc"}}""",
            json.encodeToString(request),
        )
        assertEquals("""{"reset":true}""", json.encodeToString(FolderView(reset = true)))
    }
}
