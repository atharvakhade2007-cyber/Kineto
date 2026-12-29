package com.example.kineto.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import android.view.ViewGroup
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import java.io.File
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.LocalGroupedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A real picture of the file instead of the generic type mark, for the kinds Android can
 * draw without another library: photos, the first frame of a video, and the first page of
 * a PDF. Everything else keeps its type mark.
 *
 * Both the small chips and the full preview read from the same small memory cache, so a
 * row never decodes the same picture twice.
 */
private val thumbCache = LruCache<String, Bitmap>(64)

/** Drops every decoded preview from memory, used when Incognito turns on. */
internal fun clearThumbCache() {
    thumbCache.evictAll()
}

private fun loadThumb(context: Context, uri: Uri, mimeType: String, fileName: String, px: Int): Bitmap? {
    val key = "$uri|$px"
    // Incognito leaves no decoded thumbnails in memory: drop what is cached and do not
    // add the picture being decoded now.
    val incognito = runCatching { AppPreferences.isIncognito(context) }.getOrDefault(false)
    if (incognito) {
        thumbCache.evictAll()
    } else {
        thumbCache.get(key)?.let { return it }
    }
    val kind = fileKindFor(mimeType, fileName)
    val bitmap = runCatching {
        when (kind) {
            FileKind.IMAGE -> imageThumb(context, uri, px)
            FileKind.VIDEO -> videoThumb(context, uri, px)
            FileKind.PDF -> pdfThumb(context, uri, px)
            else -> null
        }
    }.getOrNull()
    if (bitmap != null && !incognito) thumbCache.put(key, bitmap)
    return bitmap
}

private fun imageThumb(context: Context, uri: Uri, px: Int): Bitmap? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        // The system thumbnail is best when it works, but a file the app no longer owns
        // can be refused, so fall through to a plain sampled decode.
        runCatching {
            context.contentResolver.loadThumbnail(uri, Size(px, px), null)
        }.getOrNull()?.let { return it }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, bounds)
    }
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > px * 2) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return context.contentResolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input, null, options)
    }
}

private fun videoThumb(context: Context, uri: Uri, px: Int): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                100_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                px,
                px
            )
        } else {
            retriever.getFrameAtTime(100_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    } catch (e: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun pdfThumb(context: Context, uri: Uri, px: Int): Bitmap? {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
    val renderer = try {
        PdfRenderer(descriptor)
    } catch (e: Exception) {
        descriptor.close()
        return null
    }
    return try {
        if (renderer.pageCount <= 0) return null
        val page = renderer.openPage(0)
        val width = px.coerceAtLeast(1)
        val height = (width * (page.height.toFloat() / page.width.toFloat()))
            .toInt()
            .coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        page.close()
        bitmap
    } catch (e: Exception) {
        null
    } finally {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }
}

private fun readTextPreview(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArray(4096)
        val read = input.read(buffer)
        if (read <= 0) "" else String(buffer, 0, read, Charsets.UTF_8)
    }
}.getOrNull()

/** Loads one picture for a URI, off the main thread. Null when the type has no picture. */
@Composable
fun rememberFileThumb(
    uri: Uri?,
    mimeType: String,
    fileName: String,
    px: Int = 160
): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    if (uri == null) return null
    val bitmap by produceState<Bitmap?>(initialValue = null, uri, mimeType, fileName, px) {
        value = withContext(Dispatchers.IO) { loadThumb(context, uri, mimeType, fileName, px) }
    }
    return bitmap?.asImageBitmap()
}

/**
 * Square tile for a file: its own picture when there is one, its type mark when not.
 * A tap opens the full preview.
 */
@Composable
fun FileThumbSurface(
    uri: Uri?,
    mimeType: String,
    fileName: String,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    onClick: (() -> Unit)? = null
) {
    val grouped = LocalGroupedColors.current
    val picture = rememberFileThumb(uri, mimeType, fileName, px = 160)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(grouped.cardSoft)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (picture != null) {
            Image(
                bitmap = picture,
                contentDescription = fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            FileTypeMark(
                mimeType = mimeType,
                fileName = fileName,
                color = grouped.onPill,
                modifier = Modifier.fillMaxSize(0.56f)
            )
        }
    }
}

/** Formats that Android's built-in VideoView can normally decode. */
internal fun isNativeVideo(fileName: String, mimeType: String): Boolean {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    val mime = mimeType.lowercase()
    if (ext in setOf("mkv", "avi", "wmv", "flv", "ts", "mpg", "mpeg", "m2ts", "vob", "ogv")) return false
    if (mime == "video/x-matroska" || mime == "video/x-msvideo" || mime == "video/x-ms-wmv") return false
    return ext in setOf("mp4", "m4v", "webm", "mov", "3gp", "3g2") || mime.startsWith("video/")
}

/** Real MIME for the external player, even when the provider reports a generic type. */
internal fun externalMimeFor(fileName: String, mimeType: String): String {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    val mapped = when (ext) {
        "mkv" -> "video/x-matroska"
        "avi" -> "video/x-msvideo"
        "wmv" -> "video/x-ms-wmv"
        "flv" -> "video/x-flv"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mp4", "m4v" -> "video/mp4"
        "3gp" -> "video/3gpp"
        "ts", "m2ts" -> "video/mp2t"
        "mpg", "mpeg" -> "video/mpeg"
        else -> ""
    }
    // A known extension always wins over a generic or wrong provider type, so the
    // external player gets a readable MIME type for the file it is handed.
    if (mapped.isNotBlank()) return mapped
    val declared = mimeType.trim()
    if (declared.isNotBlank() && declared != "*/*" && declared != "application/octet-stream" &&
        !declared.endsWith("/*")
    ) return declared
    return declared.ifBlank { "application/octet-stream" }
}

/**
 * The full preview: the picture large, the first lines of a text file, a video that the
 * phone can decode, or a short note when the phone has no way to draw this type.
 * Unsupported video containers go straight to an external player instead of a stuck
 * buffering dialog. "Open with" hands the file to another app.
 */
@Composable
fun FilePreviewDialog(
    uri: Uri?,
    mimeType: String,
    fileName: String,
    onDismiss: () -> Unit
) {
    if (uri == null) return
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    val kind = fileKindFor(mimeType, fileName)
    if (kind == FileKind.VIDEO) {
        VideoPreviewDialog(uri, mimeType, fileName, onDismiss)
        return
    }
    // Back clears the preview state before the dialog closes, so it cannot reopen.
    BackHandler(enabled = true) { onDismiss() }
    val picture = rememberFileThumb(uri, mimeType, fileName, px = 900)
    val text by produceState<String?>(initialValue = null, uri, kind) {
        value = if (kind == FileKind.DOC || kind == FileKind.CODE) {
            withContext(Dispatchers.IO) { readTextPreview(context, uri) }
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = fileName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (picture != null) {
                    Image(
                        bitmap = picture,
                        contentDescription = fileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(grouped.cardSoft)
                    )
                }
                if (text != null) {
                    HorizontalDivider(color = grouped.hairline)
                    Text(
                        text = text.orEmpty().take(2000),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(4.dp)
                    )
                }
                if (picture == null && text == null) {
                    Text(
                        text = "This file has no preview on the phone. Open it in another app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                openFileExternally(context, uri, mimeType)
                onDismiss()
            }) { Text("Open with") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

/** Hands one URI to whatever app the phone has for its type. */
fun openFileExternally(
    context: Context,
    uri: Uri,
    mimeType: String,
    fileName: String = ""
): Boolean {
    val type = externalMimeFor(fileName.ifBlank { uri.lastPathSegment.orEmpty() }, mimeType)
    val safeUri = shareableUri(context, uri)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(safeUri, type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

/** Makes a file:// URI safe for another app through the app FileProvider. */
internal fun shareableUri(context: Context, uri: Uri): Uri {
    if (uri.scheme != "file") return uri
    val file = uri.path?.let { File(it) } ?: return uri
    val authority = context.packageName + ".files"
    runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()?.let { return it }
    return runCatching {
        val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
        val copy = File(dir, file.name)
        if (!copy.exists() || copy.length() != file.length()) {
            file.copyTo(copy, overwrite = true)
        }
        FileProvider.getUriForFile(context, authority, copy)
    }.getOrDefault(uri)
}

@Composable
private fun VideoPreviewDialog(
    uri: Uri,
    mimeType: String,
    fileName: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val grouped = LocalGroupedColors.current
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    var attempt by remember(uri) { mutableStateOf(0) }
    var videoView by remember(uri) { mutableStateOf<VideoView?>(null) }
    val native = isNativeVideo(fileName, mimeType)
    // Clear the preview state first on system Back, before the dialog window pops.
    BackHandler(enabled = true) { onDismiss() }

    DisposableEffect(uri) {
        onDispose {
            runCatching { videoView?.stopPlayback() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = fileName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!native) {
                    Text(
                        text = "This video format cannot play in Kineto. Open it in another video app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = grouped.onPill
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(androidx.compose.ui.graphics.Color.Black)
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
                                val sourceKey = uri.toString() + "#" + attempt
                                if (view.tag != sourceKey) {
                                    view.tag = sourceKey
                                    playbackError = null
                                    runCatching { view.stopPlayback() }
                                    view.setVideoURI(shareableUri(context, uri))
                                    view.setOnPreparedListener { player ->
                                        player.isLooping = false
                                        view.start()
                                    }
                                    view.setOnErrorListener { _, _, _ ->
                                        playbackError = "This video cannot play in Kineto."
                                        true
                                    }
                                }
                            }
                        )
                    }
                    if (playbackError != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = playbackError.orEmpty() + " Open it in another app.",
                                style = MaterialTheme.typography.bodySmall,
                                color = grouped.onPill,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                playbackError = null
                                attempt += 1
                            }) { Text("Retry") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                openFileExternally(context, uri, mimeType, fileName)
                onDismiss()
            }) { Text("Open with another app") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
