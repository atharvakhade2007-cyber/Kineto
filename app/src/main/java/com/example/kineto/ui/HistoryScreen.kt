package com.example.kineto.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.kineto.model.QueuedItem
import com.example.kineto.repository.HistoryStore
import com.example.kineto.ui.components.ChevronLeft
import com.example.kineto.ui.components.GroupSection
import com.example.kineto.ui.components.GroupedSurface
import com.example.kineto.ui.components.Hairline
import com.example.kineto.ui.components.RowAction
import com.example.kineto.ui.components.SegmentedTabs
import com.example.kineto.ui.components.pressBounce
import com.example.kineto.ui.theme.LocalGroupedColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Last-48-hour transfer history in both directions. Entries older than 48 hours are pruned. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HistoryScreen(onBack: () -> Unit) {
    val grouped = LocalGroupedColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val entries by HistoryStore.entries.collectAsState()
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }

    var filter by remember { mutableStateOf(0) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    // File availability is checked live; the slow tick reflects files removed elsewhere.
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            tick++
        }
    }

    // Pager pages mirror All / Sent / Received. Swiping anywhere in the list area
    // changes the page, and the top tabs animate to the same page.
    val pagerState = rememberPagerState(initialPage = filter, pageCount = { 3 })
    LaunchedEffect(pagerState.currentPage) {
        if (filter != pagerState.currentPage) filter = pagerState.currentPage
    }

    fun openEntry(entry: HistoryStore.Entry): Boolean {
        val item = entry.toQueuedItem() ?: return false
        return openReceiptFile(context, item)
    }

    fun shareEntry(entry: HistoryStore.Entry) {
        val item = entry.toQueuedItem() ?: return
        val uri = resolveShareUri(context, item) ?: return
        val type = entry.mimeType.takeIf { it.isNotBlank() && it != "*/*" } ?: "*/*"
        val send = Intent(Intent.ACTION_SEND)
            .setType(type)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, "Share file")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(chooser) }
    }

    fun copyChecksumAndPath(entry: HistoryStore.Entry) {
        scope.launch {
            val hash = withContext(Dispatchers.IO) { HistoryStore.sha256(context, entry) }
            val path = entry.path.ifBlank { entry.uri.ifBlank { entry.name } }
            val text = if (hash.isBlank()) path else "$hash\n$path"
            clipboard.setPrimaryClip(ClipData.newPlainText("Checksum", text))
            Toast.makeText(context, "Copied checksum and path", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(grouped.page)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val backInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .pressBounce(backInteraction, pressedScale = 0.85f)
                    .clickable(
                        interactionSource = backInteraction,
                        indication = null,
                        onClick = onBack
                    )
                    .semantics { contentDescription = "Back" },
                contentAlignment = Alignment.Center
            ) {
                ChevronLeft(color = grouped.onPill)
            }
            Text(
                text = "History",
                style = MaterialTheme.typography.displayLarge,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )
            if (entries.isNotEmpty()) {
                RowAction(text = "Clear", onClick = { HistoryStore.clear(context) })
            }
        }

        SegmentedTabs(
            labels = listOf("All", "Sent", "Received"),
            selectedIndex = filter,
            onSelect = { index ->
                filter = index
                scope.launch { pagerState.animateScrollToPage(index) }
            }
        )

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            key = { it }
        ) { page ->
        val pageEntries = when (page) {
            1 -> entries.filter { it.direction == HistoryStore.DIR_SENT }
            2 -> entries.filter { it.direction == HistoryStore.DIR_RECEIVED }
            else -> entries
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (pageEntries.isEmpty()) {
                item {
                    GroupedSurface(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (entries.isEmpty()) {
                                "No transfers in the last 48 hours."
                            } else {
                                "No transfers in this view."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = grouped.onPill,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)
                        )
                    }
                }
            } else {
                item {
                    GroupSection(title = "LAST 48 HOURS") {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            pageEntries.forEachIndexed { index, entry ->
                                if (index > 0) Hairline(startIndent = 16.dp)
                                val available = remember(entry.uri, tick) {
                                    HistoryStore.isAvailable(context, entry)
                                }
                                Box {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = available) {
                                                if (!openEntry(entry)) {
                                                    Toast.makeText(
                                                        context,
                                                        "Could not open this file.",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                            .padding(
                                                start = 16.dp,
                                                end = 4.dp,
                                                top = 12.dp,
                                                bottom = 12.dp
                                            ),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = entry.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = directionLabel(entry.direction) + " \u00b7 " +
                                                    entry.transport + " \u00b7 " +
                                                    humanSize(entry.sizeBytes) + " \u00b7 " +
                                                    timeLabel(entry.at),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = FontFamily.Monospace,
                                                color = grouped.onPill,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (!available) {
                                            Text(
                                                text = "Missing",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = grouped.onPill,
                                                modifier = Modifier.padding(start = 8.dp)
                                            )
                                        }
                                        val menuInteraction = remember { MutableInteractionSource() }
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .pressBounce(menuInteraction, pressedScale = 0.88f)
                                                .clickable(
                                                    interactionSource = menuInteraction,
                                                    indication = null,
                                                    onClick = {
                                                        expandedId = if (expandedId == entry.id) {
                                                            null
                                                        } else {
                                                            entry.id
                                                        }
                                                    }
                                                )
                                                .semantics { contentDescription = "More actions" },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "\u22ef",
                                                style = MaterialTheme.typography.titleMedium,
                                                color = grouped.onPill
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = expandedId == entry.id,
                                        onDismissRequest = { expandedId = null }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Open") },
                                            enabled = available,
                                            onClick = {
                                                expandedId = null
                                                openEntry(entry)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Re-send / Share") },
                                            enabled = available,
                                            onClick = {
                                                expandedId = null
                                                shareEntry(entry)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Reveal folder") },
                                            onClick = {
                                                expandedId = null
                                                entry.toQueuedItem()?.let {
                                                    openReceiptFolder(context, it)
                                                }
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Copy checksum/path") },
                                            enabled = available,
                                            onClick = {
                                                expandedId = null
                                                copyChecksumAndPath(entry)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Remove from history") },
                                            onClick = {
                                                expandedId = null
                                                HistoryStore.remove(context, entry.id)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

private fun HistoryStore.Entry.toQueuedItem(): QueuedItem? {
    if (uri.isBlank()) return null
    return QueuedItem(
        id = id,
        fileName = name,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        contentUri = Uri.parse(uri),
        status = status,
        source = QueuedItem.SOURCE_PC
    )
}

private fun resolveShareUri(context: Context, item: QueuedItem): Uri? {
    val raw = item.contentUri
    if (raw.scheme != "file") return raw
    val file = raw.path?.let { File(it) } ?: return null
    if (!file.exists()) return null
    val authority = context.packageName + ".files"
    return runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()
        ?: runCatching {
            val dir = File(context.cacheDir, "receipts").apply { mkdirs() }
            val copy = File(dir, file.name)
            if (!copy.exists() || copy.length() != file.length()) {
                file.copyTo(copy, overwrite = true)
            }
            FileProvider.getUriForFile(context, authority, copy)
        }.getOrNull()
}

private fun directionLabel(direction: String): String =
    if (direction == HistoryStore.DIR_RECEIVED) "Received" else "Sent"

private fun timeLabel(at: Long): String =
    SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(at))

private fun humanSize(bytes: Long): String = when {
    bytes <= 0 -> "unknown size"
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000L -> "%.1f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}
