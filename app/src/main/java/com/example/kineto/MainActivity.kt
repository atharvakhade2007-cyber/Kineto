package com.example.kineto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import com.example.kineto.clipboard.ClipboardHandoff
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.UsbLink
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.HistoryStore
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.DirectionalTransferOverlay
import com.example.kineto.ui.QueuedItemsScreen
import com.example.kineto.update.UpdateScheduler
import com.example.kineto.ui.theme.KinetoTheme
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.viewmodel.QueueViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: QueueViewModel by viewModels()

    /**
     * The PC server follows the PC link: plugging into a PC (or enabling USB
     * tethering) starts it, and losing that link stops it. Manual Start/Stop stays
     * available in the app for all other times.
     */
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val incoming = intent ?: return
            when (incoming.action) {
                UsbLink.ACTION_USB_STATE,
                ACTION_TETHER_STATE_CHANGED ->
                    viewModel.refreshUsbState(this@MainActivity)

                // A charger sends these too, so re-read the link state after a short
                // pause instead of trusting "power connected" alone.
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED ->
                    window.decorView.postDelayed({
                        viewModel.refreshUsbState(this@MainActivity)
                    }, 900L)
            }
        }
    }

    private companion object {
        const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
    }

    private var usbReceiverRegistered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Draw behind both system bars. The Scaffold passes the bar sizes to every
        // screen as insets, so no content sits under the clock or the home bar.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        AppPreferences.ensureLoaded(this)
        // Restores the persisted queue and re-grants access to the shared URIs.
        TransferQueueRepository.init(this)
        // Brings back the finished transfers, so "Recent" survives a restart.
        NearbyTransferManager.init(this)
        // Loads the last-48-hour history and prunes older records.
        HistoryStore.init(this)
        // Schedules the quiet 12-hour GitHub release check.
        UpdateScheduler.schedule(this)

        // The notification permission is asked on the first Start tap, not on a cold
        // launch, so the app opens without a system dialog.
        viewModel.startNetworkMonitoring(this)
        registerUsbReceiver()
        viewModel.refreshUsbState(this)

        // Do not start the server on a plain launch. refreshUsbState starts it only
        // when a PC data link or USB tethering is active; otherwise the user taps Start.
        if (savedInstanceState == null) {
            handleShareIntent(intent)
            // Consume the share intent: Android re-delivers the original intent after a
            // configuration change, which would enqueue the same files again.
            setIntent(Intent(this, MainActivity::class.java))
        }

        setContent {
            val forceDark by AppPreferences.forceDark.collectAsState()
            val dark = forceDark || isSystemInDarkTheme()
            ApplyAppearance(dark = dark)
            // A long send must not stop because the screen turned off.
            val transfers by NearbyTransferManager.transfers.collectAsState()
            val busy = transfers.any { it.state == NearbyTransferManager.State.ACTIVE }
            LaunchedEffect(busy) {
                if (busy) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            KinetoTheme(darkTheme = dark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = LocalGroupedColors.current.page
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        QueuedItemsScreen(viewModel = viewModel)
                        // Drawn above every tab so the share animation is never clipped.
                        DirectionalTransferOverlay()
                    }
                }
            }
        }
    }

    /**
     * Keeps the window and the status/navigation bar icons on the same side as the app's
     * palette. Without this, "Dark theme" on a light phone gives white icons on white.
     */
    @Composable
    private fun ApplyAppearance(dark: Boolean) {
        val activity = LocalContext.current as? ComponentActivity ?: return
        LaunchedEffect(dark) {
            val page = 0xFF000000.toInt()
            activity.window.setBackgroundDrawable(ColorDrawable(page))
            val controller = WindowCompat.getInsetsController(
                activity.window,
                activity.window.decorView
            )
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    override fun onStart() {
        super.onStart()
        NearbyTransferManager.setAppVisible(true)
        // Re-check the link when returning from tethering settings or another app.
        viewModel.refreshUsbState(this)
    }

    /**
     * Android 10+ only lets the app that owns the focused window read the clipboard.
     * onStart runs before that, so the automatic handoff waits for focus. The switch
     * is off by default.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && AppPreferences.clipboardHandoff.value) {
            ClipboardHandoff.capture(this, explicit = false)
        }
    }

    override fun onStop() {
        NearbyTransferManager.setAppVisible(false)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        // A singleTop activity receives later shares here; consume the intent so a
        // process/activity recreation cannot replay the same files.
        setIntent(Intent(this, MainActivity::class.java))
    }

    private fun registerUsbReceiver() {
        if (usbReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbLink.ACTION_USB_STATE)
            addAction(ACTION_TETHER_STATE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(usbReceiver, filter)
            }
            usbReceiverRegistered = true
        } catch (e: Exception) {
            usbReceiverRegistered = false
        }
    }

    override fun onDestroy() {
        // A real close clears both active queues. File pickers and NFC intents only
        // pause or reuse this activity, so they do not reach this path.
        if (isFinishing && !isChangingConfigurations) {
            TransferQueueRepository.clear()
        }
        if (usbReceiverRegistered) {
            runCatching { unregisterReceiver(usbReceiver) }
            usbReceiverRegistered = false
        }
        super.onDestroy()
    }

    /** Extracts shared files or text from ACTION_SEND / ACTION_SEND_MULTIPLE and queues them. */
    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return

        val uris = extractSharedUris(intent)
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                // Keep the grant right now: the activity may already be open, and some
                // providers revoke temporary access as soon as this callback returns.
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                viewModel.enqueue(
                    this,
                    uri,
                    intent.type,
                    QueuedItem.SOURCE_PHONE,
                    shared = true
                )
            }
            return
        }

        if (action == Intent.ACTION_SEND) {
            // Text shared from another app becomes a small .txt file, so it can
            // travel the same way as every other item.
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            if (!text.isNullOrBlank()) viewModel.enqueueText(this, text)
        }
    }

    /** Reads EXTRA_STREAM first, then falls back to ClipData for gallery and file apps. */
    private fun extractSharedUris(intent: Intent): List<Uri> {
        val found = LinkedHashSet<Uri>()
        val extra = runCatching { intent.extras?.get(Intent.EXTRA_STREAM) }.getOrNull()
        when (extra) {
            is Uri -> found += extra
            is Iterable<*> -> extra.forEach { value ->
                when (value) {
                    is Uri -> found += value
                    is String -> Uri.parse(value)?.let { found += it }
                }
            }
            is Array<*> -> extra.forEach { value ->
                when (value) {
                    is Uri -> found += value
                    is String -> Uri.parse(value)?.let { found += it }
                }
            }
            is String -> Uri.parse(extra)?.let { found += it }
        }
        if (found.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) {
                for (index in 0 until clip.itemCount) {
                    clip.getItemAt(index)?.uri?.let { found += it }
                }
            }
        }
        return found.toList()
    }
}
