package org.cloudreve.android.ui.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.DownloadBadgeState
import org.cloudreve.android.ui.files.FileKind
import org.cloudreve.android.ui.files.FilesViewModel
import org.cloudreve.android.ui.files.subtitleFor
import org.cloudreve.android.ui.theme.CloudrevePalette
import java.io.File

enum class PreviewKind { IMAGE, SVG, VIDEO, AUDIO, PDF, MARKDOWN, CSV, ARCHIVE, HTML, OFFICE, TEXT }

fun previewKindOf(file: FileObject): PreviewKind? {
    val ext = file.name.substringAfterLast('.', "").lowercase()
    return when {
        ext == "svg" && file.size <= TEXT_LIMIT -> PreviewKind.SVG
        ext in RASTER -> PreviewKind.IMAGE
        (ext == "md" || ext == "markdown") && file.size <= TEXT_LIMIT -> PreviewKind.MARKDOWN
        (ext == "csv" || ext == "tsv") && file.size <= TEXT_LIMIT -> PreviewKind.CSV
        (ext == "html" || ext == "htm") && file.size <= TEXT_LIMIT -> PreviewKind.HTML
        ext in ARCHIVES -> PreviewKind.ARCHIVE
        ext in OFFICE -> PreviewKind.OFFICE
        FileKind.of(file) == FileKind.VIDEO -> PreviewKind.VIDEO
        FileKind.of(file) == FileKind.AUDIO -> PreviewKind.AUDIO
        FileKind.of(file) == FileKind.PDF -> PreviewKind.PDF
        FileKind.of(file) in setOf(FileKind.DOCUMENT, FileKind.CODE, FileKind.SPREADSHEET) &&
            ext in PLAIN_TEXT && file.size <= TEXT_LIMIT -> PreviewKind.TEXT
        else -> null
    }
}

private val RASTER = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
private val ARCHIVES = setOf("zip", "tar", "gz", "tgz", "rar", "7z")
private val OFFICE = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp")
private val PLAIN_TEXT = setOf(
    "txt", "json", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "log",
    "kt", "kts", "java", "rs", "go", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cs", "swift", "rb",
    "php", "sh", "zsh", "fish", "css", "scss", "sql", "gradle", "lock", "tex",
)
private const val TEXT_LIMIT = 2L * 1024 * 1024

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreviewScreen(
    files: List<FileObject>,
    startIndex: Int,
    viewModel: FilesViewModel,
    downloadBadgeFor: (FileObject) -> DownloadBadgeState = { DownloadBadgeState.NONE },
    isFavoriteFor: (FileObject) -> Boolean = { false },
    onClose: () -> Unit,
    onShare: (FileObject) -> Unit,
    onDownload: (FileObject, Boolean) -> Unit,
    onToggleFavorite: (FileObject) -> Unit = {},
    onVersions: (FileObject) -> Unit = {},
    onRename: (FileObject) -> Unit = {},
    onMove: (FileObject) -> Unit = {},
    onDetails: (FileObject) -> Unit = {},
    onExtract: (FileObject) -> Unit = {},
    onOpenWith: (FileObject) -> Unit,
    onDelete: (FileObject) -> Unit,
    onMessage: (String) -> Unit = {},
) {
    val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, files.lastIndex)) { files.size }
    var chromeVisible by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    val current = files[pager.currentPage]
    val kind = previewKindOf(current)
    val badge = downloadBadgeFor(current)
    val isDownloaded = badge == DownloadBadgeState.DOWNLOADED || badge == DownloadBadgeState.OFFLINE
    val isFav = isFavoriteFor(current)
    val darkMedia = kind == PreviewKind.IMAGE || kind == PreviewKind.VIDEO
    val systemDark = isSystemInDarkTheme()

    BackHandler(onBack = onClose)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = if (darkMedia) Color.Black else MaterialTheme.colorScheme.background,
        contentColor = if (darkMedia) Color.White else MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pager,
                beyondViewportPageCount = 1,
                userScrollEnabled = kind == PreviewKind.IMAGE || kind == PreviewKind.VIDEO,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                PreviewPage(
                    file = files[page],
                    viewModel = viewModel,
                    darkTheme = darkMedia || systemDark,
                    onTap = { chromeVisible = !chromeVisible },
                    onOpenWith = { onOpenWith(files[page]) },
                    onDownload = { onDownload(files[page], false) },
                    onExtract = { onExtract(files[page]) },
                    onDismiss = onClose,
                    onMessage = onMessage,
                )
            }

            AnimatedVisibility(visible = chromeVisible, enter = fadeIn(), exit = fadeOut()) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                current.name,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    append(subtitleFor(current.size, current.updatedAt, false))
                                    if (files.size > 1) append(" - ${pager.currentPage + 1} of ${files.size}")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (darkMedia) Color.White.copy(alpha = 0.72f)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        IconButton(onClick = { onDownload(current, false) }) {
                            Icon(
                                if (isDownloaded) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                contentDescription = if (isDownloaded) "Downloaded" else "Download",
                                tint = if (isDownloaded) CloudrevePalette.success()
                                else if (darkMedia) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        IconButton(onClick = { onShare(current) }) {
                            Icon(Icons.Rounded.Link, contentDescription = "Share")
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More")
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (isFav) "Remove offline copy" else "Keep offline") },
                                    leadingIcon = { Icon(Icons.Rounded.OfflinePin, null) },
                                    onClick = { menuOpen = false; onToggleFavorite(current) },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (isDownloaded) "Download again" else "Download") },
                                    leadingIcon = { Icon(Icons.Rounded.Download, null) },
                                    onClick = { menuOpen = false; onDownload(current, isDownloaded) },
                                )
                                if (kind == PreviewKind.ARCHIVE) {
                                    DropdownMenuItem(
                                        text = { Text("Extract to folder") },
                                        leadingIcon = { Icon(Icons.Rounded.Unarchive, null) },
                                        onClick = { menuOpen = false; onExtract(current) },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Version history") },
                                    leadingIcon = { Icon(Icons.Rounded.History, null) },
                                    onClick = { menuOpen = false; onVersions(current) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) },
                                    onClick = { menuOpen = false; onRename(current) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Move to") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.DriveFileMove, null) },
                                    onClick = { menuOpen = false; onMove(current) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Details") },
                                    leadingIcon = { Icon(Icons.Rounded.Info, null) },
                                    onClick = { menuOpen = false; onDetails(current) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Open with another app") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                                    onClick = { menuOpen = false; onOpenWith(current) },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                                    onClick = { menuOpen = false; onDelete(current) },
                                )
                            }
                        }
                    },
                    colors = if (darkMedia) TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Black.copy(alpha = 0.58f),
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White,
                    ) else TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun chromeTopPadding(): androidx.compose.ui.unit.Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp

@Composable
private fun PreviewPage(
    file: FileObject,
    viewModel: FilesViewModel,
    darkTheme: Boolean,
    onTap: () -> Unit,
    onOpenWith: () -> Unit,
    onDownload: () -> Unit,
    onExtract: () -> Unit,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    when (previewKindOf(file)) {
        PreviewKind.IMAGE -> ImagePreview(file, viewModel, onTap, onDismiss)
        PreviewKind.VIDEO -> MediaPreview(file, viewModel, onTap)
        PreviewKind.AUDIO -> AudioPreview(file, viewModel)
        PreviewKind.PDF -> PdfPreview(file, viewModel, onTap)
        PreviewKind.MARKDOWN -> MarkdownPreview(file, viewModel, darkTheme, onMessage)
        PreviewKind.CSV -> CsvPreview(file, viewModel)
        PreviewKind.ARCHIVE -> ArchivePreview(file, viewModel, onExtract)
        PreviewKind.SVG, PreviewKind.HTML -> WebDocPreview(file, viewModel, darkTheme, onMessage)
        PreviewKind.OFFICE -> OfficeFallbackPreview(file, onOpenWith, onDownload)
        PreviewKind.TEXT -> TextPreview(file, viewModel, darkTheme, onMessage)
        null -> NoPreview(file, onOpenWith)
    }
}

@Composable
private fun NoPreview(file: FileObject, onOpenWith: () -> Unit) {
    val kind = FileKind.of(file)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Icon(kind.icon, contentDescription = null, tint = kind.tint, modifier = Modifier.size(72.dp))
            Text("No preview for this file type", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
            Button(onClick = onOpenWith, modifier = Modifier.padding(top = 16.dp)) { Text("Open with another app") }
        }
    }
}

@Composable
internal fun LoadingOverlay(progress: Float?, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (progress != null) CircularProgressIndicator(progress = { progress }) else CircularProgressIndicator()
    }
}

@Composable
internal fun rememberLocalCopy(file: FileObject, viewModel: FilesViewModel): Triple<File?, Float?, String?> {
    val context = LocalContext.current
    var local by remember(file.id) { mutableStateOf<File?>(null) }
    var progress by remember(file.id) { mutableStateOf<Float?>(null) }
    var error by remember(file.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(file.id) {
        runCatching { viewModel.localCopy(context, file) { progress = it } }
            .onSuccess { local = it }
            .onFailure { error = it.message ?: "Download failed" }
    }
    return Triple(local, progress, error)
}

@Composable
internal fun FullWidthError(message: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.error)
    }
}
