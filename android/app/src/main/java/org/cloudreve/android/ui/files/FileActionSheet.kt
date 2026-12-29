package org.cloudreve.android.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.FormatColorReset
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.DownloadBadgeState

/**
 * Per-file actions as a bottom sheet (the Files app pattern): the file's
 * identity on top so the user knows what they are acting on, then the
 * actions in order of how often they are reached for.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileActionSheet(
    file: FileObject,
    thumbUrl: String?,
    isFavorite: Boolean,
    downloadBadge: DownloadBadgeState = DownloadBadgeState.NONE,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onOpenLocal: (() -> Unit)? = null,
    onShare: () -> Unit,
    onDownload: () -> Unit,
    onRedownload: (() -> Unit)? = null,
    onToggleFavorite: () -> Unit,
    onRename: () -> Unit,
    onFolderColor: (String?) -> Unit,
    onDelete: () -> Unit,
    onSelect: (() -> Unit)?,
    onMove: () -> Unit,
    onCopy: () -> Unit,
    onDetails: () -> Unit,
    onVersions: (() -> Unit)? = null,
    onExtract: (() -> Unit)? = null,
    onCompress: (() -> Unit)? = null,
    onShowInFolder: (() -> Unit)? = null,
    inTrash: Boolean = false,
    onRestore: () -> Unit = {},
    onDeleteForever: () -> Unit = {},
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileThumb(file, thumbUrl, size = 56.dp, downloadBadge = downloadBadge)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text(
                    file.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitleFor(file.size, file.updatedAt, file.isFolder).ifEmpty { if (file.isFolder) "Folder" else "" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (downloadBadge != DownloadBadgeState.NONE) {
                    DownloadStatePill(downloadBadge, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))

        if (inTrash) {
            SheetAction(Icons.Default.RestoreFromTrash, "Restore", onRestore)
            SheetAction(Icons.Default.DeleteForever, "Delete forever", onDeleteForever, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(24.dp))
            return@ModalBottomSheet
        }

        val hasFreshLocal = downloadBadge == DownloadBadgeState.DOWNLOADED || downloadBadge == DownloadBadgeState.OFFLINE
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), RoundedCornerShape(14.dp)),
            ) {
                FileShortcut(Icons.AutoMirrored.Filled.OpenInNew, "Open", onOpen)
                FileShortcut(Icons.Default.Link, "Share link", onShare)
                if (hasFreshLocal && onOpenLocal != null && !file.isFolder) {
                    FileShortcut(Icons.Default.OfflinePin, "Open copy", onOpenLocal)
                } else {
                    FileShortcut(Icons.Default.Download, if (file.isFolder) "Save ZIP" else "Download", onDownload)
                }
                FileShortcut(Icons.Default.DriveFileRenameOutline, "Rename", onRename)
            }
            if (file.isFolder) FolderColors(file, onFolderColor)
            if (hasFreshLocal && !file.isFolder && onRedownload != null) {
                SheetAction(Icons.Default.Download, "Download again", onRedownload)
            }
            onShowInFolder?.let { SheetAction(Icons.Default.FolderOpen, "Show in folder", it) }
            if (!file.isFolder) {
                SheetAction(
                    if (isFavorite) Icons.Default.OfflinePin else Icons.Outlined.OfflinePin,
                    if (isFavorite) "Remove offline copy" else "Keep offline",
                    onToggleFavorite,
                )
            }
            onSelect?.let { SheetAction(Icons.Default.Checklist, "Select", it) }
            SheetAction(Icons.AutoMirrored.Filled.DriveFileMove, "Move to", onMove)
            SheetAction(Icons.Default.FileCopy, "Copy to", onCopy)
            val ext = file.name.substringAfterLast('.', "").lowercase()
            if (!file.isFolder && ext in setOf("zip", "tar", "gz", "tgz", "rar", "7z") && onExtract != null) {
                SheetAction(Icons.Default.Unarchive, "Extract to...", onExtract)
            }
            if (onCompress != null) {
                SheetAction(Icons.Default.FolderZip, "Compress to ZIP", onCompress)
            }
            if (!file.isFolder && onVersions != null) {
                SheetAction(Icons.Default.History, "Version history", onVersions)
            }
            SheetAction(Icons.Outlined.Info, "Details", onDetails)
            SheetAction(Icons.Default.Delete, "Delete", onDelete, tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(24.dp))
        }
    }
}

// A compact subset of the web explorer's defaultColors.
private val folderColors = listOf(
    "Red" to "#f44336", "Orange" to "#ff9800", "Amber" to "#ffc107", "Green" to "#4caf50",
    "Teal" to "#009688", "Blue" to "#2196f3", "Purple" to "#9c27b0", "Pink" to "#e91e63",
)

@Composable
private fun FolderColors(file: FileObject, onChange: (String?) -> Unit) {
    val current = file.metadata?.get(FileObject.METADATA_ICON_COLOR)
    Text("Folder color", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 10.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
        IconButton(onClick = { onChange(null) }, enabled = current != null) {
            Icon(Icons.Default.FormatColorReset, "Reset folder color")
        }
        folderColors.forEach { (name, hex) ->
            val selected = hex.equals(current, ignoreCase = true)
            Box(
                Modifier.size(48.dp)
                    .semantics { contentDescription = name }
                    .selectable(selected, role = Role.RadioButton, onClick = { if (!selected) onChange(hex) })
                    .padding(7.dp)
                    .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .padding(4.dp)
                    .background(Color(hex.toColorInt()), CircleShape),
            )
        }
    }
}

@Composable
private fun SheetAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(label, color = if (tint == MaterialTheme.colorScheme.error) tint else Color.Unspecified) },
        leadingContent = { Icon(icon, contentDescription = null, tint = tint) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
