package org.cloudreve.android.ui.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.theme.CloudrevePalette

/**
 * File version history sheet backed by `GET /api/v4/file/info?extended=true`,
 * allowing restore (`POST /api/v4/file/version/current`) and deletion.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionsSheet(
    file: FileObject,
    loadExtended: suspend () -> FileObject,
    onRestore: suspend (String) -> Unit,
    onDelete: suspend (String) -> Unit,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var info by remember(file.id) { mutableStateOf<FileObject?>(null) }
    var loading by remember(file.id) { mutableStateOf(true) }
    var error by remember(file.id) { mutableStateOf<String?>(null) }

    suspend fun reload() {
        loading = true
        error = null
        runCatching { loadExtended() }
            .onSuccess { info = it }
            .onFailure { error = it.message ?: "Couldn't load versions" }
        loading = false
    }

    LaunchedEffect(file.id) { reload() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text("Version history", style = MaterialTheme.typography.titleMedium)
            Text(
                file.name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)

            val versions = info?.extendedInfo?.entities.orEmpty()
            val currentId = info?.primaryEntity.orEmpty()
            when {
                loading -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                }
                error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                versions.isEmpty() -> Text(
                    "No version history recorded for this file.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
                else -> versions.forEachIndexed { idx, v ->
                    val isCurrent = v.id == currentId
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    formatSize(v.size),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (isCurrent) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = CloudrevePalette.success().copy(alpha = 0.14f),
                                    ) {
                                        Text(
                                            "Current",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = CloudrevePalette.success(),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                buildString {
                                    append(formatDate(v.createdAt).ifEmpty { v.createdAt })
                                    v.storagePolicy?.name?.takeIf { it.isNotBlank() }?.let { append(" - $it") }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!isCurrent) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        runCatching { onRestore(v.id) }
                                            .onSuccess {
                                                onMessage("Restored version")
                                                reload()
                                            }
                                            .onFailure { onMessage(it.message ?: "Restore failed") }
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.Restore, null, Modifier.size(16.dp))
                                Text(" Use")
                            }
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        runCatching { onDelete(v.id) }
                                            .onSuccess {
                                                onMessage("Deleted version")
                                                reload()
                                            }
                                            .onFailure { onMessage(it.message ?: "Delete failed") }
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Delete version", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    if (idx < versions.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
