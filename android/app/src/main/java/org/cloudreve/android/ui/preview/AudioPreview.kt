package org.cloudreve.android.ui.preview

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FileKind
import org.cloudreve.android.ui.files.FilesViewModel
import org.cloudreve.android.ui.theme.CloudreveCard
import org.cloudreve.android.util.CrUri
import java.io.File

/**
 * Dedicated audio player matching Cloudreve's MusicPlayer controls: seek bar,
 * skip -10/+10s, playback speed, loop toggle, and instant local-copy reuse.
 */
@Composable
fun AudioPreview(file: FileObject, viewModel: FilesViewModel) {
    val context = LocalContext.current
    val uriResult by produceState<Result<Uri>?>(initialValue = null, file.id) {
        value = runCatching {
            when (val model = viewModel.previewMediaModel(context, file)) {
                is File -> Uri.fromFile(model)
                is Uri -> model
                is String -> Uri.parse(model)
                else -> throw IllegalStateException("Unsupported audio model")
            }
        }
    }
    var playerError by remember(file.id) { mutableStateOf<String?>(null) }
    var isPlaying by remember(file.id) { mutableStateOf(false) }
    var positionMs by remember(file.id) { mutableLongStateOf(0L) }
    var durationMs by remember(file.id) { mutableLongStateOf(0L) }
    var speed by remember(file.id) { mutableFloatStateOf(1f) }
    var loop by remember(file.id) { mutableStateOf(false) }

    val player = remember(file.id) {
        ExoPlayer.Builder(context).build().also { p ->
            p.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (p.duration > 0L) durationMs = p.duration
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    playerError = error.errorCodeName
                }
            })
        }
    }

    DisposableEffect(player) { onDispose { player.release() } }

    LaunchedEffect(uriResult) {
        val u = uriResult?.getOrNull() ?: return@LaunchedEffect
        player.setMediaItem(
            MediaItem.Builder()
                .setUri(u)
                .setMediaMetadata(MediaMetadata.Builder().setTitle(file.name).build())
                .build(),
        )
        player.prepare()
        player.playWhenReady = true
    }

    LaunchedEffect(player, isPlaying) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            if (player.duration > 0L) durationMs = player.duration
            delay(250L)
        }
    }

    val failure = playerError ?: uriResult?.exceptionOrNull()?.message
    when {
        failure != null -> FullWidthError("Couldn't play audio ($failure)")
        uriResult == null -> LoadingOverlay(null)
        else -> Box(
            Modifier
                .fillMaxSize()
                .padding(top = chromeTopPadding(), start = 24.dp, end = 24.dp, bottom = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            CloudreveCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(120.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(FileKind.AUDIO.tint.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = FileKind.AUDIO.tint,
                            modifier = Modifier.size(56.dp),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(
                        file.name,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        CrUri.parentDisplayName(file.path),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(20.dp))
                    Slider(
                        value = if (durationMs > 0L) positionMs.toFloat().coerceIn(0f, durationMs.toFloat()) else 0f,
                        valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                        onValueChange = { player.seekTo(it.toLong()); positionMs = it.toLong() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatClock(positionMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(formatClock(durationMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { player.seekTo((player.currentPosition - 10_000L).coerceAtLeast(0L)) }) {
                            Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 seconds")
                        }
                        FilledIconButton(
                            onClick = { if (player.isPlaying) player.pause() else player.play() },
                            shape = CircleShape,
                            modifier = Modifier.size(56.dp),
                        ) {
                            Icon(
                                if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        IconButton(onClick = { player.seekTo((player.currentPosition + 10_000L).coerceAtMost(durationMs.coerceAtLeast(0L))) }) {
                            Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds")
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        listOf(1f, 1.25f, 1.5f, 2f).forEach { s ->
                            FilterChip(
                                selected = speed == s,
                                onClick = { speed = s; player.setPlaybackSpeed(s) },
                                label = { Text("${if (s % 1f == 0f) s.toInt() else s}x") },
                            )
                        }
                        IconButton(
                            onClick = {
                                loop = !loop
                                player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                            },
                        ) {
                            Icon(
                                if (loop) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "Toggle loop",
                                tint = if (loop) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}
