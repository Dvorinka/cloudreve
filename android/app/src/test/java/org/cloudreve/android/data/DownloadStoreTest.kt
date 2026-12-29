package org.cloudreve.android.data

import org.cloudreve.android.api.FileObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadStoreTest {

    private val file = FileObject(
        id = "f1",
        name = "report.pdf",
        path = "cloudreve://my/report.pdf",
        size = 1024L,
        updatedAt = "2026-12-28T10:00:00Z",
    )

    @Test
    fun returnsNoneWhenNotSaved() {
        assertEquals(DownloadBadgeState.NONE, downloadStateFor(file, null, null))
    }

    @Test
    fun returnsDownloadedWhenFresh() {
        val entry = DownloadedEntry(
            accountId = "default",
            path = "cloudreve://my/report.pdf",
            name = "report.pdf",
            size = 1024L,
            remoteUpdatedAt = "2026-12-28T10:00:00Z",
            downloadedAt = 100L,
        )
        assertEquals(DownloadBadgeState.DOWNLOADED, downloadStateFor(file, entry, null))
    }

    @Test
    fun returnsStaleWhenTimestampOrSizeDiffers() {
        val oldTime = DownloadedEntry(
            path = file.path,
            name = file.name,
            size = 1024L,
            remoteUpdatedAt = "2026-12-20T10:00:00Z",
            downloadedAt = 100L,
        )
        assertEquals(DownloadBadgeState.STALE, downloadStateFor(file, oldTime, null))

        val oldSize = DownloadedEntry(
            path = file.path,
            name = file.name,
            size = 512L,
            remoteUpdatedAt = file.updatedAt,
            downloadedAt = 100L,
        )
        assertEquals(DownloadBadgeState.STALE, downloadStateFor(file, oldSize, null))
    }

    @Test
    fun archiveIgnoresSizeDifferenceWhenTimestampMatches() {
        val folder = file.copy(type = 1, size = 0L)
        val entry = DownloadedEntry(
            path = folder.path,
            name = "folder.zip",
            size = 4096L,
            remoteUpdatedAt = folder.updatedAt,
            downloadedAt = 100L,
            isArchive = true,
        )
        assertEquals(DownloadBadgeState.DOWNLOADED, downloadStateFor(folder, entry, null))
    }

    @Test
    fun favoriteOverridesDownloadedAndDetectsStaleness() {
        val dl = DownloadedEntry(
            path = file.path,
            name = file.name,
            size = 1024L,
            remoteUpdatedAt = file.updatedAt,
            downloadedAt = 100L,
        )
        val fav = FavoriteEntry(
            path = file.path,
            name = file.name,
            size = 1024L,
            localFile = "/tmp/x",
            savedAt = 100L,
            remoteUpdatedAt = file.updatedAt,
        )
        assertEquals(DownloadBadgeState.OFFLINE, downloadStateFor(file, dl, fav))
        assertEquals(
            DownloadBadgeState.STALE,
            downloadStateFor(file, dl, fav.copy(remoteUpdatedAt = "2025-01-01T00:00:00Z")),
        )
    }
}
