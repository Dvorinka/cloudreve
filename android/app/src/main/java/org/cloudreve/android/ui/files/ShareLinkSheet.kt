package org.cloudreve.android.ui.files

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.api.ShareItem

private val EXPIRY_OPTIONS = listOf(
    "Never" to 0,
    "1h" to 3_600,
    "1d" to 86_400,
    "7d" to 7 * 86_400,
    "30d" to 30 * 86_400,
)

private val DOWNLOAD_OPTIONS = listOf(
    "Unlimited" to 0,
    "1" to 1,
    "5" to 5,
    "25" to 25,
    "100" to 100,
)

enum class ShareAccessRole(val label: String, val folderOnly: Boolean = false) {
    VIEW("View & download"),
    PREVIEW("Preview only"),
    UPLOAD("Allow upload", folderOnly = true),
    EDIT("Allow edit", folderOnly = true),
    DROPBOX("Drop-box", folderOnly = true),
}

data class ShareFormParams(
    val password: String,
    val expireSeconds: Int,
    val downloads: Int,
    val allowUpload: Boolean,
    val allowEdit: Boolean,
    val previewOnly: Boolean,
    val uploadOnly: Boolean,
    val showReadme: Boolean,
    val note: String,
    val listedPublicly: Boolean,
    val slug: String?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareLinkSheet(
    file: FileObject,
    thumbUrl: String?,
    existingShare: ShareItem? = null,
    onSubmit: suspend (ShareFormParams) -> String,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isFolder = existingShare?.isFolder ?: file.isFolder
    val initialRole = remember(existingShare) {
        when {
            existingShare == null -> ShareAccessRole.VIEW
            existingShare.uploadOnly -> ShareAccessRole.DROPBOX
            existingShare.allowEdit -> ShareAccessRole.EDIT
            existingShare.allowUpload -> ShareAccessRole.UPLOAD
            existingShare.previewOnly -> ShareAccessRole.PREVIEW
            else -> ShareAccessRole.VIEW
        }
    }

    var role by remember { mutableStateOf(initialRole) }
    var usePassword by remember { mutableStateOf(existingShare?.isPrivate == true) }
    var password by remember { mutableStateOf(existingShare?.password.orEmpty()) }
    var expiry by remember { mutableIntStateOf(0) }
    var downloads by remember { mutableIntStateOf(existingShare?.remainDownloads ?: 0) }
    var note by remember { mutableStateOf(existingShare?.note.orEmpty()) }
    var slug by remember { mutableStateOf(existingShare?.slug.orEmpty()) }
    var listedPublicly by remember { mutableStateOf(existingShare?.listedPublicly == true) }
    var showReadme by remember { mutableStateOf(existingShare?.showReadme == true) }
    var creating by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileThumb(file, thumbUrl, size = 46.dp)
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(if (existingShare != null) "Edit share link" else "Create share link", style = MaterialTheme.typography.titleMedium)
                    Text(
                        existingShare?.name?.ifBlank { file.name } ?: file.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            val made = link
            if (made == null) {
                Text("Access mode", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 6.dp, bottom = 6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ShareAccessRole.entries.filter { isFolder || !it.folderOnly }.forEach { option ->
                        FilterChip(
                            selected = role == option,
                            onClick = { role = option },
                            label = { Text(option.label) },
                        )
                    }
                }

                Text("Link expires", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EXPIRY_OPTIONS.forEach { (label, seconds) ->
                        FilterChip(selected = expiry == seconds, onClick = { expiry = seconds }, label = { Text(label) })
                    }
                }

                Text("Download limit", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 20.dp, top = 10.dp, bottom = 6.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DOWNLOAD_OPTIONS.forEach { (label, count) ->
                        FilterChip(selected = downloads == count, onClick = { downloads = count }, label = { Text(label) })
                    }
                }

                ListItem(
                    modifier = Modifier.clickable { usePassword = !usePassword; if (usePassword) listedPublicly = false },
                    headlineContent = { Text("Require a password") },
                    supportingContent = { Text(if (usePassword) "Embedded in share link for one-tap open" else "Anyone with the link can access") },
                    trailingContent = {
                        Switch(
                            checked = usePassword,
                            onCheckedChange = { usePassword = it; if (it) listedPublicly = false },
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
                if (usePassword) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it.take(32) },
                        label = { Text("Password") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }

                OutlinedTextField(
                    value = slug,
                    onValueChange = { slug = it.take(64) },
                    label = { Text("Custom link slug (optional)") },
                    placeholder = { Text("my-project-files") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                )

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(255) },
                    label = { Text("Private note (optional)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                )

                if (isFolder) {
                    ListItem(
                        modifier = Modifier.clickable { showReadme = !showReadme },
                        headlineContent = { Text("Show README.md preview") },
                        trailingContent = { Switch(checked = showReadme, onCheckedChange = { showReadme = it }) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
                ListItem(
                    modifier = Modifier.clickable(enabled = !usePassword) { listedPublicly = !listedPublicly },
                    headlineContent = { Text("List on Discover directory") },
                    supportingContent = {
                        Text(if (usePassword) "Disable password to list publicly" else "Requires group permission")
                    },
                    trailingContent = {
                        Switch(
                            checked = listedPublicly && !usePassword,
                            enabled = !usePassword,
                            onCheckedChange = { listedPublicly = it },
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )

                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Button(
                        enabled = !creating && (!usePassword || password.isNotBlank()),
                        onClick = {
                            creating = true
                            scope.launch {
                                val params = ShareFormParams(
                                    password = if (usePassword) password.trim() else "",
                                    expireSeconds = expiry,
                                    downloads = downloads,
                                    allowUpload = role == ShareAccessRole.UPLOAD || role == ShareAccessRole.EDIT,
                                    allowEdit = role == ShareAccessRole.EDIT,
                                    previewOnly = role == ShareAccessRole.PREVIEW,
                                    uploadOnly = role == ShareAccessRole.DROPBOX,
                                    showReadme = showReadme,
                                    note = note.trim(),
                                    listedPublicly = listedPublicly && !usePassword,
                                    slug = slug.trim().takeIf { it.isNotEmpty() || existingShare?.slug?.isNotEmpty() == true },
                                )
                                runCatching { onSubmit(params) }
                                    .onSuccess { link = it }
                                    .onFailure { onMessage(it.message ?: "Couldn't save share link") }
                                creating = false
                            }
                        },
                    ) {
                        if (creating) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        else Text(if (existingShare != null) "Save changes" else "Create link")
                    }
                }
            } else {
                Text(
                    made,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    OutlinedButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, made.toUri())) }
                    }) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Open")
                    }
                    OutlinedButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Share link", made))
                        onMessage("Link copied")
                        onDismiss()
                    }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy")
                    }
                    Button(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, file.name)
                            putExtra(Intent.EXTRA_TEXT, made)
                        }
                        context.startActivity(Intent.createChooser(send, "Share ${file.name}"))
                        onDismiss()
                    }) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share")
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
