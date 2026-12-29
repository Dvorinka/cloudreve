package org.cloudreve.android.ui.files

import androidx.compose.ui.graphics.Color
import org.cloudreve.android.api.FileObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ExplorerFilesTest {
    private val photos = FileObject(name = "Fotky", type = 1, path = "/Fotky")
    private val first = FileObject(name = "Výlet.pdf", path = "/Výlet.pdf")
    private val second = FileObject(name = "Vylet.PDF", path = "/Vylet.PDF")
    private val files = listOf(photos, first, second)

    @Test
    fun plainAndAccentedQueriesRespectWebFilterAndSortOrder() {
        assertEquals(listOf(first, second), files.filterByName(" VYLet "))
        assertEquals(listOf(first), files.filterByName("VÝL"))
        assertEquals(listOf(photos), files.filterByName("fot"))
        assertEquals(emptyList<FileObject>(), files.filterByName("missing"))
        assertSame(files, files.filterByName(" "))
    }

    @Test
    fun previewsStayWithinMatchesAndNeverSubstituteAnotherFile() {
        val filtered = files.filterByName("výlet")
        assertEquals(listOf(first), filtered.previewableSiblings(first))
        assertEquals(listOf(second), filtered.previewableSiblings(second))
        val image = FileObject(name = "Trip.jpg", path = "/Trip.jpg")
        val video = FileObject(name = "Trip.mp4", path = "/Trip.mp4")
        assertEquals(listOf(image, video), (files + image + video).previewableSiblings(image))
    }

    @Test
    fun folderColorUsesWebMetadataWithSafeFallback() {
        fun color(value: String) = photos.copy(metadata = mapOf("customize:icon_color" to value)).iconTint()
        assertEquals(Color(0xFF15803D), color("#15803d"))
        assertEquals(FileKind.FOLDER.tint, color("#zzzzzz"))
        assertEquals(FileKind.FOLDER.tint, color("#0015803d"))
        assertEquals(FileKind.FOLDER.tint, photos.iconTint())
    }
}
