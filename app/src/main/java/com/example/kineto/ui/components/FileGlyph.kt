package com.example.kineto.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** The file families the app draws a real mark for, instead of one generic page. */
enum class FileKind { IMAGE, VIDEO, AUDIO, PDF, DOC, SHEET, SLIDES, ARCHIVE, APK, CODE, UNKNOWN }

fun fileKindFor(mimeType: String, fileName: String = ""): FileKind {
    val mime = mimeType.lowercase()
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("image/") ||
            ext in setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "svg") -> FileKind.IMAGE
        mime.startsWith("video/") ||
            ext in setOf("mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v") -> FileKind.VIDEO
        mime.startsWith("audio/") ||
            ext in setOf("mp3", "wav", "ogg", "flac", "m4a", "aac", "opus", "amr") -> FileKind.AUDIO
        mime.contains("pdf") || ext == "pdf" -> FileKind.PDF
        mime.contains("sheet") || mime == "text/csv" ||
            ext in setOf("xls", "xlsx", "csv", "ods") -> FileKind.SHEET
        mime.contains("presentation") ||
            ext in setOf("ppt", "pptx", "odp", "key") -> FileKind.SLIDES
        mime.contains("zip") || mime.contains("compressed") || mime.contains("x-tar") ||
            ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2") -> FileKind.ARCHIVE
        ext == "apk" || mime.contains("android.package") -> FileKind.APK
        ext in setOf(
            "kt", "java", "py", "js", "ts", "json", "xml", "html", "css",
            "c", "cpp", "h", "rs", "go", "sh", "yml", "yaml"
        ) -> FileKind.CODE
        mime.startsWith("text/") || mime.contains("msword") || mime.contains("document") ||
            ext in setOf("doc", "docx", "txt", "md", "rtf", "odt") -> FileKind.DOC
        else -> FileKind.UNKNOWN
    }
}

fun glyphColors(kind: FileKind): Pair<Color, Color> = when (kind) {
    FileKind.IMAGE -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.VIDEO -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.AUDIO -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.PDF -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.SHEET -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.SLIDES -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.ARCHIVE -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.APK -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.CODE -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.DOC -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
    FileKind.UNKNOWN -> Color(0xFFFFFFFF) to Color(0xFF8E8E93)
}

/** Rounded gradient tile with the mark of the file's own type. */
@Composable
fun GlyphTile(mimeType: String, modifier: Modifier = Modifier, fileName: String = "") {
    val kind = fileKindFor(mimeType, fileName)
    val (from, to) = glyphColors(kind)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(listOf(from, to))),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(20.dp)) { drawFileGlyph(kind) }
    }
}

/** The bare mark of a file's type, in one colour. Used where a gradient tile is too heavy. */
@Composable
fun FileTypeMark(
    mimeType: String,
    color: Color,
    modifier: Modifier = Modifier,
    fileName: String = ""
) {
    val kind = fileKindFor(mimeType, fileName)
    Canvas(modifier) { drawFileGlyph(kind, color.copy(alpha = 0.95f)) }
}

private fun DrawScope.drawFileGlyph(kind: FileKind, ink: Color = Color.White.copy(alpha = 0.95f)) {
    val w = size.width
    val h = size.height
    val line = (w * 0.085f).coerceAtLeast(1.1f)
    val stroke = Stroke(width = line, cap = StrokeCap.Round, join = StrokeJoin.Round)

    fun page(): Path = Path().apply {
        moveTo(w * 0.17f, h * 0.07f)
        lineTo(w * 0.63f, h * 0.07f)
        lineTo(w * 0.84f, h * 0.28f)
        lineTo(w * 0.84f, h * 0.93f)
        lineTo(w * 0.17f, h * 0.93f)
        close()
    }

    when (kind) {
        FileKind.IMAGE -> {
            drawRoundRect(
                ink,
                Offset(w * 0.1f, h * 0.16f),
                Size(w * 0.8f, h * 0.68f),
                CornerRadius(line * 2f),
                style = stroke
            )
            drawCircle(ink, radius = w * 0.055f, center = Offset(w * 0.3f, h * 0.34f))
            val ridge = Path().apply {
                moveTo(w * 0.2f, h * 0.72f)
                lineTo(w * 0.4f, h * 0.48f)
                lineTo(w * 0.54f, h * 0.64f)
                lineTo(w * 0.64f, h * 0.54f)
                lineTo(w * 0.8f, h * 0.72f)
            }
            drawPath(ridge, ink, style = stroke)
        }

        FileKind.VIDEO -> {
            drawRoundRect(
                ink,
                Offset(w * 0.1f, h * 0.16f),
                Size(w * 0.8f, h * 0.68f),
                CornerRadius(line * 2f),
                style = stroke
            )
            val play = Path().apply {
                moveTo(w * 0.43f, h * 0.34f)
                lineTo(w * 0.43f, h * 0.66f)
                lineTo(w * 0.67f, h * 0.5f)
                close()
            }
            drawPath(play, ink)
        }

        FileKind.AUDIO -> {
            val bars = listOf(0.26f, 0.54f, 0.8f, 0.46f, 0.3f)
            bars.forEachIndexed { index, fraction ->
                val x = w * (0.12f + index * 0.19f)
                val height = h * fraction
                drawRoundRect(
                    ink,
                    Offset(x, (h - height) / 2f),
                    Size(w * 0.11f, height),
                    CornerRadius(w * 0.055f)
                )
            }
        }

        FileKind.PDF -> {
            drawPath(page(), ink, style = stroke)
            val fold = Path().apply {
                moveTo(w * 0.63f, h * 0.07f)
                lineTo(w * 0.63f, h * 0.28f)
                lineTo(w * 0.84f, h * 0.28f)
            }
            drawPath(fold, ink, style = stroke)
            drawLine(
                ink,
                Offset(w * 0.3f, h * 0.72f),
                Offset(w * 0.7f, h * 0.72f),
                line * 1.6f,
                StrokeCap.Round
            )
        }

        FileKind.DOC -> {
            drawPath(page(), ink, style = stroke)
            listOf(0.48f, 0.6f, 0.72f).forEach { y ->
                drawLine(
                    ink,
                    Offset(w * 0.3f, h * y),
                    Offset(if (y == 0.72f) w * 0.58f else w * 0.7f, h * y),
                    line,
                    StrokeCap.Round
                )
            }
        }

        FileKind.SHEET -> {
            drawPath(page(), ink, style = stroke)
            drawLine(ink, Offset(w * 0.5f, h * 0.38f), Offset(w * 0.5f, h * 0.8f), line, StrokeCap.Round)
            listOf(0.45f, 0.6f, 0.75f).forEach { y ->
                drawLine(ink, Offset(w * 0.28f, h * y), Offset(w * 0.73f, h * y), line, StrokeCap.Round)
            }
        }

        FileKind.SLIDES -> {
            drawRoundRect(
                ink,
                Offset(w * 0.1f, h * 0.14f),
                Size(w * 0.8f, h * 0.54f),
                CornerRadius(line * 1.6f),
                style = stroke
            )
            drawLine(ink, Offset(w * 0.5f, h * 0.68f), Offset(w * 0.5f, h * 0.82f), line, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.36f, h * 0.84f), Offset(w * 0.64f, h * 0.84f), line, StrokeCap.Round)
        }

        FileKind.ARCHIVE -> {
            drawPath(page(), ink, style = stroke)
            listOf(0.34f, 0.48f, 0.62f).forEachIndexed { index, y ->
                val filled = index % 2 == 0
                drawRoundRect(
                    if (filled) ink else Color.Transparent,
                    Offset(w * 0.44f, h * y),
                    Size(w * 0.14f, h * 0.09f),
                    CornerRadius(line),
                    style = Stroke(line)
                )
            }
        }

        FileKind.APK -> {
            drawRoundRect(
                ink,
                Offset(w * 0.12f, h * 0.16f),
                Size(w * 0.76f, h * 0.68f),
                CornerRadius(line * 2f),
                style = stroke
            )
            drawLine(ink, Offset(w * 0.14f, h * 0.4f), Offset(w * 0.86f, h * 0.4f), line, StrokeCap.Round)
            drawLine(ink, Offset(w * 0.5f, h * 0.16f), Offset(w * 0.5f, h * 0.28f), line, StrokeCap.Round)
        }

        FileKind.CODE -> {
            val left = Path().apply {
                moveTo(w * 0.4f, h * 0.28f)
                lineTo(w * 0.2f, h * 0.5f)
                lineTo(w * 0.4f, h * 0.72f)
            }
            val right = Path().apply {
                moveTo(w * 0.6f, h * 0.28f)
                lineTo(w * 0.8f, h * 0.5f)
                lineTo(w * 0.6f, h * 0.72f)
            }
            drawPath(left, ink, style = stroke)
            drawPath(right, ink, style = stroke)
        }

        FileKind.UNKNOWN -> {
            drawPath(page(), ink, style = stroke)
            drawLine(ink, Offset(w * 0.3f, h * 0.6f), Offset(w * 0.7f, h * 0.6f), line, StrokeCap.Round)
        }
    }
}

/**
 * Direction mark for a transfer.
 *
 * Sent: a light arrow that rises to the right, drawn thin.
 * Received: a heavier arrow that falls to the right.
 * The two marks point opposite ways, so the roles never look alike.
 */
@Composable
fun TransferArrow(
    outgoing: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.size(width = 26.dp, height = 16.dp)) {
        val w = size.width
        val h = size.height
        val line = if (outgoing) 1.6.dp.toPx() else 2.2.dp.toPx()
        val cap = StrokeCap.Round
        val tail = Offset(w * 0.10f, if (outgoing) h * 0.84f else h * 0.16f)
        val head = Offset(w * 0.92f, if (outgoing) h * 0.16f else h * 0.84f)

        drawLine(color, tail, head, line, cap)

        val dx = head.x - tail.x
        val dy = head.y - tail.y
        val length = kotlin.math.hypot(dx, dy)
        val ux = dx / length
        val uy = dy / length
        val barb = length * 0.36f
        val angle = 0.52f
        val c = cos(angle)
        val s = sin(angle)
        drawLine(
            color,
            head,
            Offset(head.x - barb * (ux * c - uy * s), head.y - barb * (uy * c + ux * s)),
            line,
            cap
        )
        drawLine(
            color,
            head,
            Offset(head.x - barb * (ux * c + uy * s), head.y - barb * (uy * c - ux * s)),
            line,
            cap
        )
    }
}

/**
 * Settings mark: a solid gear with eight teeth and a round hole. A filled body reads as a
 * gear, where thin rays around a ring read as a brightness or theme toggle.
 */
@Composable
fun GearIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(21.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outer = size.minDimension * 0.5f
        val root = outer * 0.76f
        val hole = outer * 0.33f
        val teeth = 8
        val step = (Math.PI * 2.0 / teeth).toFloat()
        val path = Path().apply {
            fillType = PathFillType.EvenOdd
            for (index in 0 until teeth) {
                val base = index * step
                val points = listOf(
                    base - step * 0.30f to root,
                    base - step * 0.17f to outer,
                    base + step * 0.17f to outer,
                    base + step * 0.30f to root
                )
                points.forEachIndexed { point, (angle, radius) ->
                    val x = center.x + cos(angle) * radius
                    val y = center.y + sin(angle) * radius
                    if (index == 0 && point == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
            close()
            addOval(
                Rect(
                    left = center.x - hole,
                    top = center.y - hole,
                    right = center.x + hole,
                    bottom = center.y + hole
                )
            )
        }
        drawPath(path, color)
    }
}

/** Back mark: a single chevron, sized to match the gear. */
@Composable
fun ChevronLeft(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(21.dp)) {
        val line = 2.dp.toPx()
        drawLine(
            color,
            Offset(size.width * 0.62f, size.height * 0.2f),
            Offset(size.width * 0.34f, size.height * 0.5f),
            line,
            StrokeCap.Round
        )
        drawLine(
            color,
            Offset(size.width * 0.34f, size.height * 0.5f),
            Offset(size.width * 0.62f, size.height * 0.8f),
            line,
            StrokeCap.Round
        )
    }
}

/** Small minus mark for the remove badge. */
@Composable
fun MinusGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(10.dp)) {
        drawLine(
            color,
            Offset(0f, size.height / 2f),
            Offset(size.width, size.height / 2f),
            1.8.dp.toPx(),
            StrokeCap.Round
        )
    }
}
