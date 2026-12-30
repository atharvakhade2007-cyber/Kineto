package com.example.kineto.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.example.kineto.model.QueuedItem
import com.example.kineto.ui.components.FilePreviewDialog
import com.example.kineto.ui.theme.KinetoTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Instrumented tests for the preview flow.
 *
 * The tests use a fake server layer and a local cache file, so they do not need a
 * running Ktor server, a network link or a PC.
 *
 * Run with:
 *   ./gradlew connectedDebugAndroidTest
 * or only this class:
 *   ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.example.kineto.ui.PreviewFlowTest
 */
class PreviewFlowTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    /** The server layer, replaced by a fake so no network is touched. */
    private interface PreviewServer {
        fun openPreview(item: QueuedItem): Boolean
        fun cancelDownload(itemId: String)
        fun activeDownloadIds(): Set<String>
    }

    private class FakePreviewServer : PreviewServer {
        val opened = mutableListOf<String>()
        val cancelled = mutableSetOf<String>()
        private val active = mutableSetOf<String>()

        fun startDownload(itemId: String) {
            active += itemId
        }

        override fun openPreview(item: QueuedItem): Boolean {
            opened += item.id
            return true
        }

        override fun cancelDownload(itemId: String) {
            cancelled += itemId
            active -= itemId
        }

        override fun activeDownloadIds(): Set<String> = active.toSet()
    }

    private fun sampleItem(): QueuedItem {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "preview-flow-note.txt")
        file.writeText("Preview flow test note")
        return QueuedItem(
            id = "preview-flow-item",
            fileName = "preview-flow-note.txt",
            mimeType = "text/plain",
            sizeBytes = file.length(),
            contentUri = Uri.fromFile(file),
            status = QueuedItem.STATUS_COMPLETED,
            source = QueuedItem.SOURCE_PC
        )
    }

    @Composable
    private fun PreviewHarness(server: PreviewServer, item: QueuedItem) {
        var previewItem by remember { mutableStateOf<QueuedItem?>(null) }
        var downloads by remember { mutableStateOf(setOf(item.id)) }

        Column(modifier = Modifier.testTag("harness")) {
            Button(
                onClick = {
                    val sessionId = item.previewSessionId
                    if (sessionId == null || !server.openPreview(item)) {
                        previewItem = item
                    }
                },
                modifier = Modifier.testTag("open-preview")
            ) {
                Text("Open preview")
            }
            Button(
                onClick = {
                    server.cancelDownload(item.id)
                    downloads = downloads - item.id
                },
                modifier = Modifier.testTag("cancel-download")
            ) {
                Text("Cancel download")
            }
            Text("Downloads left: ${downloads.size}", modifier = Modifier.testTag("download-count"))

            val shown = previewItem
            if (shown != null) {
                FilePreviewDialog(
                    uri = shown.contentUri,
                    mimeType = shown.mimeType,
                    fileName = shown.fileName,
                    onDismiss = { previewItem = null }
                )
            }
        }
    }

    @Test
    fun openPreview_showsPreview_andClosingHidesIt() {
        val server = FakePreviewServer()
        val item = sampleItem()
        rule.setContent { KinetoTheme { PreviewHarness(server, item) } }

        rule.onNodeWithTag("open-preview").performClick()
        rule.onNodeWithText("preview-flow-note.txt").assertIsDisplayed()
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("Close").assertDoesNotExist()
        assertTrue(server.opened.contains(item.id))
    }

    @Test
    fun reopenPreview_fromTheSameItem_worksAgain() {
        val server = FakePreviewServer()
        val item = sampleItem()
        rule.setContent { KinetoTheme { PreviewHarness(server, item) } }

        rule.onNodeWithTag("open-preview").performClick()
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("Close").assertDoesNotExist()

        rule.onNodeWithTag("open-preview").performClick()
        rule.onNodeWithText("preview-flow-note.txt").assertIsDisplayed()
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("Close").assertDoesNotExist()
        assertTrue(server.opened.count { it == item.id } >= 2)
    }

    @Test
    fun cancelDownload_whilePreviewIsOpen_keepsPreviewOpen() {
        val server = FakePreviewServer()
        val item = sampleItem()
        server.startDownload(item.id)
        rule.setContent { KinetoTheme { PreviewHarness(server, item) } }

        rule.onNodeWithTag("open-preview").performClick()
        rule.onNodeWithText("preview-flow-note.txt").assertIsDisplayed()

        rule.onNodeWithTag("cancel-download").performClick()
        rule.onNodeWithText("Downloads left: 0").assertIsDisplayed()
        // The preview is still open after the download is cancelled.
        rule.onNodeWithText("preview-flow-note.txt").assertIsDisplayed()
        assertTrue(server.cancelled.contains(item.id))
        assertTrue(server.activeDownloadIds().isEmpty())
    }
}
