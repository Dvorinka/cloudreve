package org.cloudreve.android.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.api.ArchivedEntry
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FileKind
import org.cloudreve.android.ui.files.FilesViewModel
import org.cloudreve.android.ui.files.formatSize

data class ArchiveNode(
    val name: String,
    val fullPath: String,
    val size: Long,
    val isDirectory: Boolean,
)

/**
 * Projects a flat archive entry list into one virtual directory level.
 * Pure helper for unit testing.
 */
fun buildArchiveFolderView(
    entries: List<ArchivedEntry>,
    currentDir: String,
    query: String = "",
): List<ArchiveNode> {
    val q = query.trim().lowercase()
    if (q.isNotEmpty()) {
        return entries
            .filter { it.name.lowercase().contains(q) }
            .map { e ->
                val clean = e.name.trimEnd('/')
                ArchiveNode(
                    name = clean,
                    fullPath = clean,
                    size = e.size,
                    isDirectory = e.isDirectory || e.name.endsWith('/'),
                )
            }
            .sortedWith(compareByDescending<ArchiveNode> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    val prefix = currentDir.trim('/').let { if (it.isEmpty()) "" else "$it/" }
    val seen = LinkedHashMap<String, ArchiveNode>()
    entries.forEach { raw ->
        val normalized = raw.name.replace('\\', '/').trimStart('/')
        if (prefix.isNotEmpty() && !normalized.startsWith(prefix)) return@forEach
        val rel = normalized.removePrefix(prefix).trimEnd('/')
        if (rel.isEmpty()) return@forEach
        val slash = rel.indexOf('/')
        if (slash < 0) {
            val isDir = raw.isDirectory || raw.name.endsWith('/')
            seen.putIfAbsent(
                rel,
                ArchiveNode(
                    name = rel,
                    fullPath = if (prefix.isEmpty()) rel else "$prefix$rel",
                    size = if (isDir) 0L else raw.size,
                    isDirectory = isDir,
                ),
            )
        } else {
            val dirName = rel.substring(0, slash)
            seen[dirName] = ArchiveNode(
                name = dirName,
                fullPath = if (prefix.isEmpty()) dirName else "$prefix$dirName",
                size = 0L,
                isDirectory = true,
            )
        }
    }
    return seen.values.sortedWith(
        compareByDescending<ArchiveNode> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
    )
}

@Composable
fun ArchivePreview(
    file: FileObject,
    viewModel: FilesViewModel,
    onExtract: () -> Unit,
) {
    val result by produceState<Result<List<ArchivedEntry>>?>(initialValue = null, file.id) {
        value = runCatching { viewModel.listArchive(file.path) }
    }
    var currentDir by remember(file.id) { mutableStateOf("") }
    var query by remember(file.id) { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(top = chromeTopPadding())) {
        val loaded = result
        when {
            loaded == null -> LoadingOverlay(null)
            loaded.isFailure -> FullWidthError(
                loaded.exceptionOrNull()?.message ?: "Couldn't inspect archive",
            )
            else -> {
                val entries = loaded.getOrDefault(emptyList())
                val visible = remember(entries, currentDir, query) {
                    buildArchiveFolderView(entries, currentDir, query)
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${entries.size} entries",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            formatSize(entries.sumOf { it.size }) + " uncompressed",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = onExtract) {
                        Icon(Icons.Rounded.Unarchive, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Extract")
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Filter archive entries") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (query.isBlank() && currentDir.isNotEmpty()) {
                    val parts = currentDir.split('/').filter { it.isNotEmpty() }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { currentDir = "" }) { Text("Root") }
                        parts.forEachIndexed { idx, seg ->
                            Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            val target = parts.take(idx + 1).joinToString("/")
                            TextButton(onClick = { currentDir = target }) {
                                Text(seg, fontWeight = if (idx == parts.lastIndex) FontWeight.SemiBold else FontWeight.Normal)
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                LazyColumn(Modifier.fillMaxSize()) {
                    items(visible, key = { it.fullPath }) { node ->
                        val kind = FileKind.of(FileObject(name = node.name, type = if (node.isDirectory) 1 else 0))
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(enabled = node.isDirectory) {
                                currentDir = node.fullPath
                            },
                            leadingContent = {
                                Icon(
                                    if (node.isDirectory) Icons.Rounded.Folder else kind.icon,
                                    contentDescription = null,
                                    tint = if (node.isDirectory) FileKind.FOLDER.tint else kind.tint,
                                )
                            },
                            headlineContent = {
                                Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = if (!node.isDirectory) {
                                { Text(formatSize(node.size)) }
                            } else null,
                        )
                    }
                }
            }
        }
    }
}
