package com.example.kineto.ui.components

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.LocalGroupedColors

/**
 * Tile-sized preview of a file: the mark of its own type, name, size and an optional
 * "−" badge that takes it out of the list without touching the original file.
 */
@Composable
fun FileChip(
    fileName: String,
    mimeType: String,
    sizeBytes: Long,
    modifier: Modifier = Modifier,
    uri: Uri? = null,
    badge: String? = null,
    onPreview: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null
) {
    val grouped = LocalGroupedColors.current
    // The chip lifts into place instead of just appearing.
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (appear.value < 1f) {
            appear.animateTo(1f, tween(AppMotion.NORMAL_MS, easing = AppMotion.glide))
        }
    }

    Box(modifier = modifier.padding(top = 6.dp, end = 6.dp)) {
        Column(
            modifier = Modifier
                .width(124.dp)
                .graphicsLayer {
                    alpha = appear.value
                    val scale = 0.92f + 0.08f * appear.value
                    scaleX = scale
                    scaleY = scale
                    translationY = (1f - appear.value) * 14.dp.toPx()
                }
                .clip(RoundedCornerShape(16.dp))
                .background(grouped.cardSoft)
                .border(0.75.dp, grouped.hairline, RoundedCornerShape(16.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FileThumbSurface(
                uri = uri,
                mimeType = mimeType,
                fileName = fileName,
                modifier = Modifier.size(38.dp),
                onClick = onPreview
            )
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = humanSize(sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = grouped.onPill
            )
            if (badge != null) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (onRemove != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-6).dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(grouped.card)
                    .border(0.75.dp, grouped.hairline, CircleShape)
                    .semantics { contentDescription = "Remove $fileName" }
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center
            ) {
                MinusGlyph(color = grouped.onPill)
            }
        }
    }
}

/** "Add" tile that opens the system picker, sized like a file chip. */
@Composable
fun AddFileTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val grouped = LocalGroupedColors.current
    Column(
        modifier = modifier
            .width(96.dp)
            .height(126.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, grouped.hairline, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(grouped.brandSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "+",
                style = MaterialTheme.typography.titleLarge,
                color = grouped.brand
            )
        }
        Text(
            text = "Add",
            style = MaterialTheme.typography.labelSmall,
            color = grouped.onPill,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

private fun humanSize(bytes: Long): String = when {
    bytes <= 0L -> "—"
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.0f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
