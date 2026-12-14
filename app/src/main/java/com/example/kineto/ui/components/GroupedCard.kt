package com.example.kineto.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.kineto.ui.theme.LocalGroupedColors

/**
 * iOS "inset grouped" card: a hairline bordered surface on the tinted page. Elevation is
 * only used where something floats (HUD, sheets), so lists stay flat and calm.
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
        color = grouped.card,
        border = BorderStroke(0.75.dp, grouped.hairline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content
        )
    }
}

/** Grouped surface without the built-in padding, for cards that lay themselves out. */
@Composable
fun GroupedSurface(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val grouped = LocalGroupedColors.current
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = grouped.card,
        border = BorderStroke(0.75.dp, grouped.hairline),
        content = { content() }
    )
}

/** Small grey group heading, the way iOS labels list sections. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        color = LocalGroupedColors.current.onPill
    )
}
