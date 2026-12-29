package org.cloudreve.android.ui.files

import androidx.compose.ui.graphics.Color
import org.cloudreve.android.api.FileObject
import java.text.Normalizer

private val accents = Regex("[\u0300-\u036f]+")
private val rgbColor = Regex("#[a-fA-F0-9]{6}")

private fun String.withoutAccents() = Normalizer.normalize(this, Normalizer.Form.NFD).replace(accents, "")

// Match the web list filter. Explicit accents narrow the search, plain letters match both.
internal fun List<FileObject>.filterByName(filter: String): List<FileObject> {
    val query = filter.trim().lowercase()
    if (query.isEmpty()) return this
    val fold = query.withoutAccents() == query
    return filter { file ->
        val name = file.name.lowercase()
        query in name || (fold && query in name.withoutAccents())
    }
}

internal fun FileObject.iconTint(): Color {
    val hex = metadata?.get(FileObject.METADATA_ICON_COLOR)
    if (hex == null || !rgbColor.matches(hex)) return FileKind.of(this).tint
    return Color(0xFF000000 or hex.substring(1).toLong(16))
}

internal fun List<FileObject>.previewableSiblings(file: FileObject): List<FileObject> {
    val kind = FileKind.of(file)
    val gallery = kind == FileKind.IMAGE || kind == FileKind.VIDEO
    val siblings = filter {
        val other = FileKind.of(it)
        !it.isFolder && (other == kind || gallery && (other == FileKind.IMAGE || other == FileKind.VIDEO))
    }
    return if (siblings.any { it.path == file.path }) siblings else listOf(file)
}
