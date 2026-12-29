package org.cloudreve.android.ui.preview

import org.cloudreve.android.api.ArchivedEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveTreeTest {
    private val entries = listOf(
        ArchivedEntry(name = "docs/guide.md", size = 1200, isDirectory = false),
        ArchivedEntry(name = "docs/images/logo.png", size = 800, isDirectory = false),
        ArchivedEntry(name = "README.md", size = 300, isDirectory = false),
    )

    @Test
    fun projectsRootLevelAndSubfolders() {
        val root = buildArchiveFolderView(entries, "")
        assertEquals(listOf("docs", "README.md"), root.map { it.name })
        assertTrue(root[0].isDirectory)

        val docs = buildArchiveFolderView(entries, "docs")
        assertEquals(listOf("images", "guide.md"), docs.map { it.name })
    }

    @Test
    fun filtersAcrossEntireArchiveWhenSearching() {
        val hits = buildArchiveFolderView(entries, "", query = "logo")
        assertEquals(1, hits.size)
        assertEquals("docs/images/logo.png", hits[0].fullPath)
    }
}
