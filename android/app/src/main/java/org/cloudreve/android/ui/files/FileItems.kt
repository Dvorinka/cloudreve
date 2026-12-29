package org.cloudreve.android.ui.files

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SyncProblem
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.DownloadBadgeState
import org.cloudreve.android.ui.theme.CloudrevePalette

data class FileActions(
    val onOpen: () -> Unit,
    val onLongPress: () -> Unit,
    val onMore: (() -> Unit)? = null,
)

@Composable
fun rememberThumbUrl(viewModel: FilesViewModel, file: FileObject): String? {
    val bucket = System.currentTimeMillis() / THUMB_TTL_MS
    val url by produceState<String?>(initialValue = null, file.id, bucket) {
        value = viewModel.thumbUrl(file)
    }
    return url
}

@Composable
fun badgeColorFor(badge: DownloadBadgeState): Color = when (badge) {
    DownloadBadgeState.DOWNLOADED -> CloudrevePalette.success()
    DownloadBadgeState.OFFLINE -> MaterialTheme.colorScheme.primary
    DownloadBadgeState.STALE -> CloudrevePalette.warning()
    DownloadBadgeState.NONE -> Color.Transparent
}

fun badgeLabelFor(badge: DownloadBadgeState): String = when (badge) {
    DownloadBadgeState.DOWNLOADED -> "Downloaded"
    DownloadBadgeState.OFFLINE -> "Offline"
    DownloadBadgeState.STALE -> "Update"
    DownloadBadgeState.NONE -> ""
}

@Composable
fun DownloadStatePill(badge: DownloadBadgeState, modifier: Modifier = Modifier) {
    if (badge == DownloadBadgeState.NONE) return
    val tint = badgeColorFor(badge)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(0.5.dp, tint.copy(alpha = 0.35f)),
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = when (badge) {
                    DownloadBadgeState.OFFLINE -> Icons.Default.OfflinePin
                    DownloadBadgeState.STALE -> Icons.Default.SyncProblem
                    else -> Icons.Default.Check
                },
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(11.dp),
            )
            Text(
                badgeLabelFor(badge),
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun FileThumb(
    file: FileObject,
    thumbUrl: String?,
    size: Dp?,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    iconSize: Dp = (size ?: 48.dp) / 2,
    downloading: Boolean = false,
    downloadProgress: Float? = null,
    downloadBadge: DownloadBadgeState = DownloadBadgeState.NONE,
    sourceAccent: Color? = null,
) {
    val kind = FileKind.of(file)
    val shape = RoundedCornerShape(corner)
    val badgeTint = badgeColorFor(downloadBadge)

    Box(
        modifier = modifier.then(if (size != null) Modifier.size(size) else Modifier),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(kind.tint.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbUrl != null) {
                SubcomposeAsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(thumbUrl)
                        .crossfade(180)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    loading = { KindIcon(kind, iconSize) },
                    error = { KindIcon(kind, iconSize) },
                )
            } else {
                KindIcon(kind, iconSize)
            }
            if (downloading) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center,
                ) {
                    val ring = Modifier.size(iconSize * 1.15f)
                    if (downloadProgress != null) {
                        CircularProgressIndicator(
                            progress = { downloadProgress },
                            modifier = ring,
                            strokeWidth = 3.dp,
                            color = Color.White,
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = ring,
                            strokeWidth = 3.dp,
                            color = Color.White,
                        )
                    }
                }
            }
        }
        if (sourceAccent != null) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(sourceAccent)
                    .border(1.5.dp, MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            )
        }
        if (downloadBadge != DownloadBadgeState.NONE && !downloading) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(badgeTint)
                    .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = when (downloadBadge) {
                        DownloadBadgeState.OFFLINE -> Icons.Default.OfflinePin
                        DownloadBadgeState.STALE -> Icons.Default.SyncProblem
                        else -> Icons.Default.Check
                    },
                    contentDescription = badgeLabelFor(downloadBadge),
                    tint = Color.White,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}

@Composable
private fun KindIcon(kind: FileKind, size: Dp) {
    Icon(kind.icon, contentDescription = null, tint = kind.tint, modifier = Modifier.size(size))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileListItem(
    file: FileObject,
    thumbUrl: String?,
    selecting: Boolean,
    selected: Boolean,
    actions: FileActions,
    downloading: Boolean = false,
    downloadProgress: Float? = null,
    downloadBadge: DownloadBadgeState = DownloadBadgeState.NONE,
    sourceAccent: Color? = null,
    subtitle: String = subtitleFor(file.size, file.updatedAt, file.isFolder),
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(if (compact) 12.dp else 8.dp)
    val badgeTint = badgeColorFor(downloadBadge)
    val highlighted = downloadBadge != DownloadBadgeState.NONE && !selected
    val targetBg = when {
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        highlighted -> badgeTint.copy(alpha = 0.09f)
        compact -> MaterialTheme.colorScheme.surfaceContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val background by animateColorAsState(targetBg, animationSpec = tween(160), label = "rowBg")
    val borderMod = when {
        selected -> Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), shape)
        highlighted -> Modifier.border(1.dp, badgeTint.copy(alpha = 0.35f), shape)
        compact -> Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
        else -> Modifier
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 0.dp else 12.dp, vertical = 1.dp)
            .clip(shape)
            .background(background)
            .then(borderMod)
            .combinedClickable(onClick = actions.onOpen, onLongClick = actions.onLongPress)
            .padding(start = 10.dp, top = 5.dp, bottom = 5.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileThumb(
            file = file,
            thumbUrl = thumbUrl,
            size = if (compact) 30.dp else 40.dp,
            corner = 9.dp,
            downloading = downloading,
            downloadProgress = downloadProgress,
            downloadBadge = downloadBadge,
            sourceAccent = sourceAccent,
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 4.dp),
        ) {
            Text(
                file.name,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 2.dp),
            ) {
                if (downloading) {
                    val pct = downloadProgress?.let { " ${(it * 100).toInt()}%" }.orEmpty()
                    Text(
                        "Downloading$pct",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                } else {
                    if (subtitle.isNotEmpty()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (downloadBadge != DownloadBadgeState.NONE) {
                        if (subtitle.isNotEmpty()) Spacer(Modifier.width(6.dp))
                        DownloadStatePill(downloadBadge)
                    }
                }
            }
        }
        if (selecting) {
            SelectionMark(selected, file.name, Modifier.padding(12.dp))
        } else {
            FileMenuButton(actions, label = "More options for ${file.name}")
        }
    }
    if (!compact) {
        HorizontalDivider(
            modifier = Modifier.padding(start = 72.dp, end = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileGridItem(
    file: FileObject,
    thumbUrl: String?,
    selecting: Boolean,
    selected: Boolean,
    actions: FileActions,
    downloading: Boolean = false,
    downloadProgress: Float? = null,
    downloadBadge: DownloadBadgeState = DownloadBadgeState.NONE,
    sourceAccent: Color? = null,
    gallery: Boolean = false,
) {
    val shape = RoundedCornerShape(if (gallery) 6.dp else 12.dp)
    val badgeTint = badgeColorFor(downloadBadge)
    val highlighted = downloadBadge != DownloadBadgeState.NONE && !selected
    val background = when {
        selected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        highlighted && !gallery -> badgeTint.copy(alpha = 0.08f)
        !gallery -> MaterialTheme.colorScheme.surfaceContainer
        else -> Color.Transparent
    }
    val borderMod = when {
        selected -> Modifier.border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f), shape)
        highlighted && !gallery -> Modifier.border(1.dp, badgeTint.copy(alpha = 0.40f), shape)
        !gallery -> Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
        else -> Modifier
    }
    Column(
        Modifier
            .clip(shape)
            .background(background)
            .then(borderMod)
            .then(if (gallery) Modifier.semantics { contentDescription = file.name } else Modifier)
            .combinedClickable(onClick = actions.onOpen, onLongClick = actions.onLongPress)
            .padding(if (gallery) 0.dp else 8.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (gallery) 1f else 1.45f)) {
            FileThumb(
                file = file,
                thumbUrl = thumbUrl,
                size = null,
                modifier = Modifier.fillMaxSize(),
                corner = if (gallery) 6.dp else 10.dp,
                iconSize = if (gallery) 40.dp else 36.dp,
                downloading = downloading,
                downloadProgress = downloadProgress,
                downloadBadge = downloadBadge,
                sourceAccent = sourceAccent,
            )
            if (FileKind.of(file) == FileKind.VIDEO) {
                Icon(
                    Icons.Default.PlayCircle,
                    contentDescription = "Video",
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier
                        .align(if (gallery) Alignment.Center else Alignment.BottomStart)
                        .padding(6.dp)
                        .size(if (gallery) 36.dp else 22.dp),
                )
            }
            if (selecting) {
                SelectionMark(selected, file.name, Modifier.align(Alignment.TopEnd).padding(6.dp))
            } else if (!gallery) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f)),
                ) {
                    FileMenuButton(actions, compact = true, label = "More options for ${file.name}")
                }
            }
        }
        if (!gallery) Column(Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp, end = 4.dp)) {
            Text(
                file.name,
                style = MaterialTheme.typography.bodyMedium,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = subtitleFor(file.size, file.updatedAt, file.isFolder)
            if (subtitle.isNotEmpty() || downloadBadge != DownloadBadgeState.NONE) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 2.dp),
                ) {
                    if (subtitle.isNotEmpty()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (downloadBadge != DownloadBadgeState.NONE) {
                        Text(
                            badgeLabelFor(downloadBadge),
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeTint,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean, fileName: String, modifier: Modifier = Modifier) {
    if (selected) {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = "Selected $fileName",
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier.size(24.dp),
        )
    } else {
        Icon(
            Icons.Outlined.CheckBoxOutlineBlank,
            contentDescription = "Not selected $fileName",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.size(24.dp),
        )
    }
}

@Composable
private fun FileMenuButton(actions: FileActions, compact: Boolean = false, label: String = "More") {
    val onMore = actions.onMore ?: return
    IconButton(onClick = onMore, modifier = if (compact) Modifier.size(28.dp) else Modifier) {
        Icon(
            Icons.Default.MoreVert,
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (compact) Modifier.size(18.dp) else Modifier,
        )
    }
}
