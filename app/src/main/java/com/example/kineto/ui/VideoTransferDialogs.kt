package com.example.kineto.ui

import android.content.Intent
import android.content.Context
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
import com.example.kineto.service.DuplicateResolutionCoordinator
import com.example.kineto.service.VideoTransferCoordinator
import com.example.kineto.transfer.DuplicateChoice
import com.example.kineto.transfer.TransferFormat
import androidx.activity.compose.BackHandler
import com.example.kineto.ui.components.externalMimeFor
import com.example.kineto.ui.components.isNativeVideo
import com.example.kineto.ui.theme.DarkCanvas
import com.example.kineto.ui.theme.DarkInk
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    Text("Preview")
                }
            }
        )
    }

    val duplicateState by DuplicateResolutionCoordinator.prompt.collectAsState()
    val duplicate = duplicateState
    if (duplicate != null) {
        AlertDialog(
            onDismissRequest = { DuplicateResolutionCoordinator.dismiss(duplicate.id) },
            title = { Text("File already exists") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = duplicate.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Choose what to do with the incoming copy from your PC. " +
                            "If you do not answer, it is saved with a new name.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        DuplicateResolutionCoordinator.decide(duplicate.id, DuplicateChoice.SKIP)
                    }) { Text("Skip") }
                    TextButton(onClick = {
                        DuplicateResolutionCoordinator.decide(duplicate.id, DuplicateChoice.AUTO_RENAME)
                    }) { Text("Auto-rename") }
                    TextButton(onClick = {
                        DuplicateResolutionCoordinator.decide(duplicate.id, DuplicateChoice.OVERWRITE)
                    }) { Text("Overwrite") }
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
    var autoRetries by remember(playback.id) { mutableStateOf(0) }
    var resumeMs by remember(playback.id) { mutableStateOf(0L) }
    val playbackKey = PlaybackStore.keyFor(playback.name, playback.totalBytes)
    val nativeVideo = isNativeVideo(playback.name, playback.mimeType)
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
    // A seek far ahead (or a file with its index at the end) can wait a long time for
    // bytes. Keep the buffering state visible, retry the stream in the background a
    // few times without closing the player, and always offer Retry / external player.
    LaunchedEffect(playback.id, playback.bufferingAhead, playback.failed, playback.disconnected, attempt) {
        stalled = false
        if (!playback.bufferingAhead || playback.failed || playback.disconnected) return@LaunchedEffect
        delay(6_000L)
        if (!playback.bufferingAhead || playback.failed || playback.disconnected) return@LaunchedEffect
        stalled = true
        if (nativeVideo && autoRetries < MAX_AUTO_RETRIES) {
            delay(2_000L)
            if (playback.bufferingAhead && !playback.failed && !playback.disconnected) {
                autoRetries += 1
                resumeMs = videoView?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: resumeMs
                attempt += 1
            }
        }
    }
    // A player error is retried in the background too; the player stays open and the
    // explicit Retry button resets the retry budget. A disconnected source is never
    // auto-retried: the user sees the clear message and can press Retry explicitly.
    LaunchedEffect(playback.id, playbackError, autoRetries, playback.disconnected, playback.failed) {
        if (playbackError == null || !nativeVideo || playback.disconnected || playback.failed) {
            return@LaunchedEffect
        }
        if (autoRetries >= MAX_AUTO_RETRIES) return@LaunchedEffect
        delay(2_500L)
        if (playbackError != null && !playback.disconnected && !playback.failed) {
            autoRetries += 1
            resumeMs = videoView?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: resumeMs
            playbackError = null
            stalled = false
            attempt += 1
        }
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
        // Clear the active preview session before the dialog window pops.
        BackHandler(enabled = true) { onClose() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(DarkCanvas)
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
                    color = DarkInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onClose) {
                    Text("Close", color = DarkInk)
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(DarkCanvas),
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
                            // Unsupported containers go straight to the external-player
                            // fallback instead of sitting on a frozen VideoView.
                            if (nativeVideo) view.setVideoURI(Uri.parse(playback.url))
                            view.setOnPreparedListener { player ->
                                player.isLooping = false
                                playbackError = null
                                // Resume a partially watched video from the shared store,
                                // or from the exact position before an automatic retry.
                                val saved = PlaybackStore.get(context, playbackKey)
                                val durationMs = player.duration.toLong()
                                val targetPos = when {
                                    resumeMs > 0L -> resumeMs
                                    saved != null -> saved.positionMs
                                    else -> 0L
                                }
                                if (targetPos >= 5_000L &&
                                    (durationMs <= 0L || targetPos < (durationMs * 95L) / 100L)
                                ) {
                                    player.seekTo(targetPos.toInt())
                                }
                                resumeMs = 0L
                                view.start()
                                val tick = object : Runnable {
                                    override fun run() {
                                        runCatching {
                                            val position = view.currentPosition.toLong().coerceAtLeast(0L)
                                            resumeMs = position
                                            if (view.isPlaying) autoRetries = 0
                                            val total = view.duration.toLong()
                                            if (total > 0L) {
                                                PlaybackStore.save(
                                                    context,
                                                    playbackKey,
                                                    position,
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
                val unsupportedFormat = !nativeVideo
                val showExternal = playbackError != null || stalled || unsupportedFormat ||
                    playback.failed || playback.bufferingAhead || playback.disconnected
                val statusText = when {
                    unsupportedFormat ->
                        "This video format cannot play in Kineto. Open it in another app."
                    playback.disconnected ->
                        "Preview stopped: source device disconnected. Reconnect the PC and " +
                            "press Retry, or close this preview."
                    playbackError != null -> playbackError + " Open it in another app."
                    playback.failed ->
                        "The stream stopped before this video finished. Press Retry to stream " +
                            "it again, or open it in another app."
                    stalled ->
                        "Still buffering. Retrying the stream in the background. Closing this " +
                            "preview does not stop downloads."
                    playback.bufferingAhead ->
                        if (autoRetries > 0) "Buffering ahead... (retry $autoRetries)"
                        else "Buffering ahead..."
                    else -> null
                }
                if (statusText != null) {
                    Column(
                        modifier = Modifier
                            .background(DarkCanvas.copy(alpha = 0.8f))
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = DarkInk,
                            textAlign = TextAlign.Center
                        )
                        // Retry and the external player stay reachable during any
                        // buffering stall, error or failed stream.
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!unsupportedFormat) {
                                TextButton(onClick = {
                                    val resumed = VideoTransferCoordinator.retryPlayback(playback.id)
                                    if (resumed || !playback.disconnected) {
                                        autoRetries = 0
                                        resumeMs = videoView?.currentPosition?.toLong()
                                            ?.coerceAtLeast(0L) ?: resumeMs
                                        playbackError = null
                                        stalled = false
                                        attempt += 1
                                    }
                                }) {
                                    Text("Retry", color = DarkInk)
                                }
                            }
                            if (showExternal) {
                                TextButton(onClick = {
                                    openPlaybackExternally(context, playback)
                                }) {
                                    Text("Open in another app", color = DarkInk)
                                }
                            }
                            TextButton(onClick = onClose) {
                                Text("Close", color = DarkInk)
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }
    }
}

private const val MAX_AUTO_RETRIES = 3

private fun videoErrorMessage(what: Int, extra: Int): String = when {
    what == MediaPlayer.MEDIA_ERROR_SERVER_DIED ->
        "The video player stopped. This does not stop the transfer."
    extra == MediaPlayer.MEDIA_ERROR_MALFORMED ->
        "This video format or codec cannot play natively."
    else -> "This video cannot play natively."
}

/**
 * Hand the live preview to an installed video player using only the loopback Range
 * proxy URL. No local temp/cache file is ever created or shared.
 */
private fun openPlaybackExternally(context: Context, playback: ActiveVideoPlayback): Boolean {
    val type = externalMimeFor(playback.name, playback.mimeType)
    val uri = Uri.parse(playback.url)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, type)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}
