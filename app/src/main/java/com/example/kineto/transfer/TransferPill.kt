package com.example.kineto.transfer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.components.FileTypeMark
import com.example.kineto.ui.components.TransferArrow
import com.example.kineto.ui.theme.LocalTransferGlowColors

/**
 * The small chip that takes over once the sheet has left: glyph, name, percent and the
 * rail. It sits at the top of the screen and leaves the app usable. A tap opens the full
 * view again.
 */
@Composable
fun TransferPill(
    session: TransferSession,
    progress: Float,
    accent: Color,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val glow = LocalTransferGlowColors.current
    val reduceMotion by AppPreferences.reduceMotion.collectAsState()
    val shape = RoundedCornerShape(22.dp)

    Row(
        modifier = modifier
            .clip(shape)
            .background(glow.capsuleScrim)
            .border(1.dp, accent.copy(alpha = 0.35f), shape)
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(accent),
            contentAlignment = Alignment.Center
        ) {
            FileTypeMark(
                mimeType = "",
                color = Color.White,
                modifier = Modifier.size(15.dp),
                fileName = session.fileName
            )
        }

        Column(
            modifier = Modifier.widthIn(min = 96.dp, max = 190.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = session.fileName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Text(
                    text = "${session.percent}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            DataRail(
                progress = progress,
                outgoing = session.outgoing,
                accent = accent,
                completed = session.isTerminal,
                reduceMotion = reduceMotion,
                modifier = Modifier
                    .width(72.dp)
                    .height(9.dp)
            )
        }

        TransferArrow(outgoing = session.outgoing, color = accent)
    }
}
