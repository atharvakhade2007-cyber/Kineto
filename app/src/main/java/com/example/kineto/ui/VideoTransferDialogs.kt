package com.example.kineto.ui

import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.kineto.repository.PlaybackStore
import com.example.kineto.service.ActiveVideoPlayback
import com.example.kineto.service.VideoTransferCoordinator
import com.example.kineto.transfer.TransferFormat
import kotlinx.coroutines.delay

/** Incoming PC video choice (Download / Play without downloading) and the live player. */
@Composable
internal fun VideoTransferDialogs() {
    val prompt by VideoTransferCoordinator.prompt.collectAsState()
    val playback by VideoTransferCoordinator.playback.collectAsState()

    val incoming = prompt
    if (incoming != null) {
        AlertDialog(
            onDismissRequest = { VideoTransferCoordinator.decide(incoming.id, "decline") },
            title = { Text("Incoming video") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = incoming.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = TransferFormat.bytes(incoming.sizeBytes) + " from your PC",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF8E8E93)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { VideoTransferCoordinator.decide(incoming.id, "download") }) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { VideoTransferCoordinator.decide(incoming.id, "stream") }) {
                    Text("Play without downloading")
                }
            }
        )
    }

    val active = playback
    if (active != null) {
        ActiveVideoPlayer(
            playback = active,
            onClose = { VideoTransferCoordinator.dismissPlayback(active.id) }
        )
    }
}

@Composable
private fun ActiveVideoPlayer(playback: ActiveVideoPlayback, onClose: () -> Unit) {
    val context = LocalContext.current
    var videoView by remember { mutableStateOf<VideoView?>(null) }
    var playbackError by remember(playback.id) { mutableStateOf<String?>(null) }
    var stalled by remember(playback.id) { mutableStateOf(false) }
    var attempt by remember(playback.id) { mutableStateOf(0) }
    val playbackKey = PlaybackStore.keyFor(playback.name, playback.totalBytes)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(playback.id) {
        onDispose {
            val view = videoView
            if (view != null) {
                runCatching {
                    val durationMs = view.duration.toLong()
                    if (durationMs > 0L) {
                        PlaybackStore.save(
                            context,
                            playbackKey,
                            view.currentPosition.toLong().coerceAtLeast(0L),
                            durationMs
                        )
                    }
                }
                runCatching { view.stopPlayback() }
            }
            mainHandler.removeCallbacksAndMessages(null)
        }
    }
    // A video with its index at the end can wait a long time for the moov atom. Do not
    // leave the user on a silent "Buffering ahead..." state forever: offer Retry/Close.
    LaunchedEffect(playback.id, playback.bufferingAhead, playback.failed) {
        stalled = false
        if (!playback.bufferingAhead || playback.failed) return@LaunchedEffect
        delay(8_000L)
        if (playback.bufferingAhead) stalled = true
    }
    val percent = if (playback.totalBytes > 0L) {
        ((playback.bytes.coerceAtMost(playback.totalBytes) * 100L) / playback.totalBytes)
            .toInt().coerceIn(0, 100)
    } else {
        0
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = playback.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onClose) {
                    Text("Close", color = Color.White)
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color(0xFF000000)),
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            val controller = MediaController(ctx)
                            setMediaController(controller)
                            controller.setAnchorView(this)
                            videoView = this
                        }
                    },
                    update = { view ->
                        val sourceKey = playback.url + "#" + attempt
                        if (view.tag != sourceKey) {
                            view.tag = sourceKey
                            playbackError = null
                            runCatching { view.stopPlayback() }
                            view.setVideoURI(Uri.parse(playback.url))
                            view.setOnPreparedListener { player ->
                                player.isLooping = false
                                playbackError = null
                                // Resume a partially watched video from the shared store.
                                val saved = PlaybackStore.get(context, playbackKey)
                                val durationMs = player.duration.toLong()
                                if (saved != null && durationMs > 0L &&
                                    saved.positionMs >= 5_000L &&
                                    saved.positionMs < (durationMs * 95L) / 100L
                                ) {
                                    player.seekTo(saved.positionMs.toInt())
                                }
                                view.start()
                                val tick = object : Runnable {
                                    override fun run() {
                                        runCatching {
                                            val total = view.duration.toLong()
                                            if (total > 0L) {
                                                PlaybackStore.save(
                                                    context,
                                                    playbackKey,
                                                    view.currentPosition.toLong().coerceAtLeast(0L),
                                                    total
                                                )
                                            }
                                        }
                                        mainHandler.postDelayed(this, 4_000L)
                                    }
                                }
                                mainHandler.removeCallbacksAndMessages(null)
                                mainHandler.postDelayed(tick, 4_000L)
                            }
                            view.setOnCompletionListener {
                                PlaybackStore.save(context, playbackKey, 0L, 0L)
                            }
                            view.setOnErrorListener { _, what, extra ->
                                playbackError = videoErrorMessage(what, extra)
                                true
                            }
                        }
                    }
                )
                val statusText = when {
                    playbackError != null -> playbackError
                    playback.failed ->
                        "The transfer stopped before this video finished. Retry or close."
                    stalled ->
                        "Still buffering. This video may need its index (moov) at the end " +
                            "before it can play. Retry, or close and wait for the transfer."
                    playback.bufferingAhead -> "Buffering ahead..."
                    else -> null
                }
                if (statusText != null) {
                    Column(
                        modifier = Modifier
                            .background(Color(0xCC000000))
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        if (playbackError != null || playback.failed || stalled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    playbackError = null
                                    stalled = false
                                    attempt += 1
                                }) {
                                    Text("Retry", color = Color.White)
                                }
                                TextButton(onClick = onClose) {
                                    Text("Close", color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val stats = buildString {
                    append("$percent%")
                    append(" \u00b7 ")
                    append(TransferFormat.bytes(playback.bytes.coerceAtMost(playback.totalBytes)))
                    append(" / ")
                    append(TransferFormat.bytes(playback.totalBytes, "unknown size"))
                    if (!playback.complete) {
                        append(" \u00b7 ")
                        append(TransferFormat.perSecond(playback.speedBps))
                        if (playback.bytes < playback.totalBytes) {
                            append(" \u00b7 ETA ")
                            append(
                                if (playback.etaSeconds > 0L) {
                                    TransferFormat.eta(playback.etaSeconds)
                                } else {
                                    "Calculating..."
                                }
                            )
                        }
                    } else {
                        append(" \u00b7 ")
                        append(if (playback.mode == "stream") "Streaming only" else "Saved to Downloads/Kineto")
                    }
                }
                Text(
                    text = stats,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFF8E8E93),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = Color.White,
                    trackColor = Color(0xFF2C2C2E)
                )
            }
        }
    }
}

private fun videoErrorMessage(what: Int, extra: Int): String = when {
    what == MediaPlayer.MEDIA_ERROR_SERVER_DIED ->
        "The video player stopped. Retry or close."
    extra == MediaPlayer.MEDIA_ERROR_MALFORMED ->
        "This video is incomplete or malformed. Wait for the transfer, Retry, or close."
    else -> "This video cannot play yet. It may be incomplete. Retry or close."
}
