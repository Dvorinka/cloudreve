package org.cloudreve.android.ui.files

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.api.ShareItem
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.ui.theme.CloudrevePalette

private enum class ShareFilter { ALL, ACTIVE, EXPIRED, DROPBOX }

/**
 * My Shares management screen matching Cloudreve Web's /shares view: filter
 * chips, search, metrics (views/downloads/expiry), edit, copy, share, and revoke.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharesScreen(
    shares: List<ShareItem>,
    loading: Boolean,
    error: String?,
    onOpenMenu: () -> Unit,
    onRefresh: () -> Unit,
    onEditShare: (ShareItem) -> Unit,
    onDeleteShare: (ShareItem) -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf(ShareFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ShareItem?>(null) }

    LaunchedEffect(Unit) { if (shares.isEmpty() && !loading) onRefresh() }

    val activeCount = remember(shares) { shares.count { !it.isEffectivelyExpired } }
    val expiredCount = remember(shares) { shares.count { it.isEffectivelyExpired } }
    val dropboxCount = remember(shares) { shares.count { it.uploadOnly } }
    val filtered = remember(shares, filter, query) {
        val q = query.trim().lowercase()
        shares.filter { s ->
            val modeOk = when (filter) {
                ShareFilter.ALL -> true
                ShareFilter.ACTIVE -> !s.isEffectivelyExpired
                ShareFilter.EXPIRED -> s.isEffectivelyExpired
                ShareFilter.DROPBOX -> s.uploadOnly
            }
            val queryOk = q.isEmpty() || s.name.lowercase().contains(q) || s.note.lowercase().contains(q) || s.slug.lowercase().contains(q)
            modeOk && queryOk
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("My Shares")
                        Text(
                            "${shares.size} link${if (shares.size == 1) "" else "s"} - $activeCount active",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onOpenMenu) {
                        Icon(Icons.Rounded.Menu, contentDescription = "Open menu")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh shares")
                    }
                },
            )
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = loading && shares.isNotEmpty(),
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = filter == ShareFilter.ALL, onClick = { filter = ShareFilter.ALL }, label = { Text("All (${shares.size})") })
                    FilterChip(selected = filter == ShareFilter.ACTIVE, onClick = { filter = ShareFilter.ACTIVE }, label = { Text("Active ($activeCount)") })
                    FilterChip(selected = filter == ShareFilter.EXPIRED, onClick = { filter = ShareFilter.EXPIRED }, label = { Text("Expired ($expiredCount)") })
                    FilterChip(selected = filter == ShareFilter.DROPBOX, onClick = { filter = ShareFilter.DROPBOX }, label = { Text("Drop-box ($dropboxCount)") })
                }
                if (shares.isNotEmpty()) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Search shares or notes") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }

                when {
                    loading && shares.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    error != null && shares.isEmpty() -> EmptyState(
                        icon = Icons.Rounded.Link,
                        title = "Couldn't load shares",
                        detail = error,
                        action = "Retry" to onRefresh,
                    )
                    filtered.isEmpty() -> EmptyState(
                        icon = Icons.Rounded.Link,
                        title = if (shares.isEmpty()) "No shared links yet" else "No matching shares",
                        detail = if (shares.isEmpty()) "Open any file or folder menu and tap Share link." else "Try a different filter or search query.",
                    )
                    else -> LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(filtered, key = { it.id }) { share ->
                            ShareRowCard(
                                share = share,
                                onCopy = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("Share link", share.url))
                                    onMessage("Share link copied")
                                },
                                onSystemShare = {
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, share.name)
                                        putExtra(Intent.EXTRA_TEXT, share.url)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share ${share.name}"))
                                },
                                onEdit = { onEditShare(share) },
                                onRevoke = { deleteTarget = share },
                            )
                        }
                    }
                }
            }
        }
    }

    deleteTarget?.let { share ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Revoke share link?") },
            text = { Text("Anyone with the link for ${share.name} will lose access immediately.") },
            confirmButton = {
                TextButton(onClick = { deleteTarget = null; onDeleteShare(share) }) {
                    Text("Revoke", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ShareRowCard(
    share: ShareItem,
    onCopy: () -> Unit,
    onSystemShare: () -> Unit,
    onEdit: () -> Unit,
    onRevoke: () -> Unit,
) {
    val kind = FileKind.of(FileObject(name = share.name, type = if (share.isFolder) 1 else 0))
    val expired = share.isEffectivelyExpired
    val statusTint = if (expired) MaterialTheme.colorScheme.error else CloudrevePalette.success()

    CloudreveCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(kind.tint.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (share.isFolder) Icons.Rounded.Folder else kind.icon,
                        contentDescription = null,
                        tint = if (share.isFolder) FileKind.FOLDER.tint else kind.tint,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        share.name.ifBlank { "Shared item" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${share.visited} views - ${share.downloaded} downloads" +
                            (share.remainDownloads?.let { " ($it left)" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ShareTag(if (expired) "Expired" else "Active", statusTint)
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ShareTag(share.accessModeLabel, MaterialTheme.colorScheme.primary)
                if (share.passwordProtected || share.isPrivate) {
                    ShareTag("Password", CloudrevePalette.warning(), showLock = true)
                }
                if (share.slug.isNotBlank()) {
                    ShareTag("/s/${share.slug}", MaterialTheme.colorScheme.secondary)
                }
            }
            if (share.note.isNotBlank()) {
                Text(
                    share.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onCopy) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy link", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = onSystemShare) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share link", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit share", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onRevoke) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Revoke share", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ShareTag(text: String, tint: Color, showLock: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(0.5.dp, tint.copy(alpha = 0.30f)),
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (showLock) Icon(Icons.Rounded.Lock, null, tint = tint, modifier = Modifier.size(11.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = tint, fontWeight = FontWeight.Medium)
        }
    }
}
