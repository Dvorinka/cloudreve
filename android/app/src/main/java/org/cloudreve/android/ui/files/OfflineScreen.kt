package org.cloudreve.android.ui.files

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.SubcomposeAsyncImage
import org.cloudreve.android.R
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.DownloadBadgeState
import org.cloudreve.android.data.DownloadedEntry
import org.cloudreve.android.data.DriveAccount
import org.cloudreve.android.data.FavoriteEntry
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.ui.theme.CloudrevePalette
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId

private enum class SavedFilter { ALL, DOWNLOADED, OFFLINE }

private data class SavedItem(
    val key: String,
    val accountId: String,
    val name: String,
    val path: String,
    val size: Long,
    val savedAt: Long,
    val remoteUpdatedAt: String,
    val badge: DownloadBadgeState,
    val favorite: FavoriteEntry? = null,
    val downloaded: DownloadedEntry? = null,
)

/**
 * Unified Downloads & Offline Hub combining files pinned for offline use and
 * files downloaded to device memory across all connected drives.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(
    favorites: List<FavoriteEntry>,
    downloads: List<DownloadedEntry> = emptyList(),
    accounts: List<DriveAccount> = emptyList(),
    showBack: Boolean = true,
    onOpenMenu: (() -> Unit)? = null,
    onBack: () -> Unit,
    onOpenFavorite: (FavoriteEntry) -> Unit,
    onOpenDownload: (DownloadedEntry) -> Unit = {},
    onRefreshFavorite: (FavoriteEntry) -> Unit,
    onRefreshAll: () -> Unit = {},
    onRemoveFavorite: (FavoriteEntry) -> Unit,
    onRemoveDownload: (DownloadedEntry) -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
) {
    if (showBack) BackHandler(onBack = onBack)
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SavedFilter.ALL) }

    val accountMap = remember(accounts) { accounts.associateBy { it.id } }
    val showAccountTag = accounts.size > 1

    val allItems = remember(favorites, downloads) {
        val byKey = LinkedHashMap<String, SavedItem>()
        favorites.forEach { fav ->
            byKey[fav.canonicalKey] = SavedItem(
                key = fav.canonicalKey,
                accountId = fav.accountId,
                name = fav.name,
                path = fav.path,
                size = fav.size,
                savedAt = fav.savedAt,
                remoteUpdatedAt = fav.remoteUpdatedAt,
                badge = DownloadBadgeState.OFFLINE,
                favorite = fav,
            )
        }
        downloads.forEach { dl ->
            val existing = byKey[dl.canonicalKey]
            if (existing != null) {
                byKey[dl.canonicalKey] = existing.copy(downloaded = dl)
            } else {
                byKey[dl.canonicalKey] = SavedItem(
                    key = dl.canonicalKey,
                    accountId = dl.accountId,
                    name = dl.name,
                    path = dl.path,
                    size = dl.size,
                    savedAt = dl.downloadedAt,
                    remoteUpdatedAt = dl.remoteUpdatedAt,
                    badge = DownloadBadgeState.DOWNLOADED,
                    downloaded = dl,
                )
            }
        }
        byKey.values.sortedByDescending { it.savedAt }
    }

    val filtered = remember(allItems, query, filter) {
        val q = query.trim().lowercase()
        allItems.filter { item ->
            val modeMatch = when (filter) {
                SavedFilter.ALL -> true
                SavedFilter.DOWNLOADED -> item.downloaded != null
                SavedFilter.OFFLINE -> item.favorite != null
            }
            val textMatch = q.isEmpty() || item.name.lowercase().contains(q)
            modeMatch && textMatch
        }
    }
    val totalBytes = allItems.sumOf { it.size }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Scaffold(
            snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Downloads & Offline")
                            Text(
                                if (allItems.isEmpty()) "Nothing saved on this device"
                                else "${allItems.size} file${if (allItems.size == 1) "" else "s"} - ${formatSize(totalBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        if (showBack) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                            }
                        } else if (onOpenMenu != null) {
                            IconButton(onClick = onOpenMenu) {
                                Icon(Icons.Rounded.Menu, contentDescription = "Open menu")
                            }
                        }
                    },
                )
            },
        ) { padding ->
            if (allItems.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(padding)) {
                    EmptyState(
                        icon = Icons.Rounded.DownloadDone,
                        title = "No saved files yet",
                        detail = "Files you download or mark Keep offline stay highlighted and ready to open here.",
                    )
                }
            } else {
                Column(Modifier.fillMaxSize().padding(padding)) {
                    CloudreveCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        Row(
                            Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(CloudrevePalette.success().copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.DownloadDone,
                                    contentDescription = null,
                                    tint = CloudrevePalette.success(),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(formatSize(totalBytes), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${allItems.size} remembered ${if (allItems.size == 1) "file" else "files"} on device",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (favorites.isNotEmpty()) {
                                TextButton(onClick = onRefreshAll) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Update")
                                }
                            }
                        }
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = filter == SavedFilter.ALL,
                            onClick = { filter = SavedFilter.ALL },
                            label = { Text("All (${allItems.size})") },
                        )
                        FilterChip(
                            selected = filter == SavedFilter.DOWNLOADED,
                            onClick = { filter = SavedFilter.DOWNLOADED },
                            label = { Text("Downloaded (${allItems.count { it.downloaded != null }})") },
                        )
                        FilterChip(
                            selected = filter == SavedFilter.OFFLINE,
                            onClick = { filter = SavedFilter.OFFLINE },
                            label = { Text("Offline (${favorites.size})") },
                        )
                    }

                    if (allItems.size >= 2) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Filter saved files") },
                            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }

                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    ) {
                        items(filtered, key = { it.key }) { item ->
                            val acc = accountMap[item.accountId]
                            SavedRow(
                                item = item,
                                accountLabel = if (showAccountTag) acc?.displayLabel else null,
                                accountAccent = if (showAccountTag) acc?.let { Color(it.accentColor) } else null,
                                onOpen = {
                                    when {
                                        item.favorite != null -> onOpenFavorite(item.favorite)
                                        item.downloaded != null -> onOpenDownload(item.downloaded)
                                    }
                                },
                                onRefresh = item.favorite?.let { fav -> { onRefreshFavorite(fav) } },
                                onRemove = {
                                    item.favorite?.let(onRemoveFavorite)
                                    item.downloaded?.let(onRemoveDownload)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedRow(
    item: SavedItem,
    accountLabel: String?,
    accountAccent: Color?,
    onOpen: () -> Unit,
    onRefresh: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    val file = FileObject(name = item.name, path = item.path, size = item.size, updatedAt = item.remoteUpdatedAt)
    val kind = FileKind.of(file)
    val localPath = item.favorite?.localFile ?: item.downloaded?.localPath.orEmpty()
    val contentUri = item.downloaded?.contentUri.orEmpty()
    val badgeTint = badgeColorFor(item.badge)

    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(46.dp)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(11.dp))
                        .background(kind.tint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    val thumbModel: Any? = when {
                        localPath.isNotBlank() && File(localPath).isFile -> File(localPath)
                        contentUri.isNotBlank() -> Uri.parse(contentUri)
                        else -> null
                    }
                    if ((kind == FileKind.IMAGE || kind == FileKind.VIDEO) && thumbModel != null) {
                        SubcomposeAsyncImage(
                            model = thumbModel,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                            error = { Icon(kind.icon, null, tint = kind.tint, modifier = Modifier.size(22.dp)) },
                            loading = { Icon(kind.icon, null, tint = kind.tint, modifier = Modifier.size(22.dp)) },
                        )
                    } else {
                        Icon(kind.icon, contentDescription = null, tint = kind.tint, modifier = Modifier.size(22.dp))
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(badgeTint),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (item.badge == DownloadBadgeState.OFFLINE) Icons.Rounded.OfflinePin else Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    val dateStr = formatDate(
                        OffsetDateTime.ofInstant(Instant.ofEpochMilli(item.savedAt), ZoneId.systemDefault()).toString(),
                    )
                    Text(
                        "${formatSize(item.size)} - $dateStr",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!accountLabel.isNullOrBlank() && accountAccent != null) {
                        Surface(
                            shape = RoundedCornerShape(5.dp),
                            color = accountAccent.copy(alpha = 0.14f),
                        ) {
                            Text(
                                accountLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = accountAccent,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            IconButton(onClick = { shareSavedCopy(context, item.name, localPath, contentUri) }) {
                Icon(
                    Icons.Rounded.Share,
                    contentDescription = stringResource(R.string.share_offline_copy),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "More", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_offline_copy)) },
                        leadingIcon = { Icon(Icons.Rounded.Share, null) },
                        onClick = {
                            menuOpen = false
                            shareSavedCopy(context, item.name, localPath, contentUri)
                        },
                    )
                    if (onRefresh != null) {
                        DropdownMenuItem(
                            text = { Text("Update copy") },
                            leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                            onClick = { menuOpen = false; onRefresh() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Remove from list") },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onRemove() },
                    )
                }
            }
        }
    }
}

private fun shareSavedCopy(context: Context, name: String, localPath: String, contentUri: String) {
    try {
        val uri: Uri = when {
            localPath.isNotBlank() && File(localPath).isFile ->
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(localPath), name)
            contentUri.isNotBlank() -> Uri.parse(contentUri)
            else -> {
                Toast.makeText(context, R.string.offline_copy_unavailable, Toast.LENGTH_SHORT).show()
                return
            }
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = context.contentResolver.getType(uri) ?: "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, null))
    } catch (_: IllegalArgumentException) {
        Toast.makeText(context, R.string.offline_copy_unavailable, Toast.LENGTH_SHORT).show()
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.offline_share_unavailable, Toast.LENGTH_SHORT).show()
    }
}
