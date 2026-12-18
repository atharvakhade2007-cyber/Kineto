package com.example.kineto.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.kineto.ui.theme.LocalGroupedColors

/**
 * Apple-style grouped card: a flat #111111 block with generous corner radius, no
 * outline and no shadow. Rows inside separate with 0.5 dp hairlines.
 */
@Composable
fun GroupedCard(
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val grouped = LocalGroupedColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = grouped.card
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

/** Flat grouped surface without the built-in padding, for cards that lay themselves out. */
@Composable
fun GroupedSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val grouped = LocalGroupedColors.current
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = grouped.card,
        content = { content() }
    )
}

/** Quiet grey section header above a grouped Apple block. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(
            letterSpacing = 0.8.sp,
            fontWeight = FontWeight.SemiBold
        ),
        color = LocalGroupedColors.current.onPill,
        textAlign = TextAlign.Start
    )
}
