package com.example.kineto.nfc

import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.network.LanPeer
import com.example.kineto.network.NetworkMonitor
import com.example.kineto.nearby.NearbyTransferService
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.DirectionalTransferOverlay
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.transfer.TransferSession
import com.example.kineto.ui.theme.KinetoTheme
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.LocalTransferGlowColors
import com.example.kineto.ui.theme.PillShape
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

private enum class TapPhase { READING, CHOOSE, SENDING, FAILED }

/**
 * The "tap to share" surface.
 *
 * Android launches this translucent window when a Kineto phone is tapped, even while
 * another app (or the home screen) is open, because of the TECH_DISCOVERED filter in the
 * manifest. It draws nothing but the transfer HUD over the app behind it, sends the
 * queued files, and closes itself when the animation finishes — so the user never has to
 * open Kineto first.
 */
class TapShareActivity : ComponentActivity() {

    private val reader = Executors.newSingleThreadExecutor()
    private val phase = mutableStateOf(TapPhase.READING)
    private val failure = mutableStateOf<String?>(null)
    private var targetOffer: TapOffer? = null
    private var started = false

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNullOrEmpty()) finish() else dispatch(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPreferences.ensureLoaded(this)
        TransferQueueRepository.init(this)

        setContent {
            val forceDark by AppPreferences.forceDark.collectAsState()
            KinetoTheme(darkTheme = forceDark || isSystemInDarkTheme()) {
                LaunchedEffect(started) {
                    if (!started) return@LaunchedEffect
                    // The overlay dismisses the session when the animation is over. The
                    // manager already times out handshakes and stalled transfers, so only
                    // guard against a connection that never leaves HANDSHAKING. Do not
                    // put a fixed deadline on FLOWING: large files legitimately take
                    // longer than a couple of minutes.
                    val handshakeDeadline = System.currentTimeMillis() + 140_000L
                    while (true) {
                        val session = NearbyTransferManager.session.value ?: break
                        if (session.phase == TransferSession.Phase.HANDSHAKING &&
                            System.currentTimeMillis() >= handshakeDeadline
                        ) {
                            NearbyTransferManager.showMessage("The transfer timed out.")
                            NearbyTransferManager.dismissSession(session.id)
                            break
                        }
                        delay(200)
                    }
                    finish()
                }

                Box(Modifier.fillMaxSize()) {
                    DirectionalTransferOverlay(
                        onPortalFinished = { if (started) finish() }
                    )
                    // READING draws nothing at all: a tag that is not a Kineto phone
                    // must never put a window on the sender's screen.
                    if (phase.value != TapPhase.SENDING && phase.value != TapPhase.READING) {
                        TapPanel(
                            phase = phase.value,
                            failure = failure.value,
                            onChoose = { filePicker.launch(arrayOf("*/*")) },
                            onCancel = { finish() }
                        )
                    }
                }
            }
        }

        readTap(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!started) readTap(intent)
    }

    override fun onResume() {
        super.onResume()
        // This window draws the tap animation itself, so the background overlay service
        // must not draw a second copy.
        NearbyTransferManager.setAppVisible(true)
        // Prefer Kineto's HCE service while this tap window is in front.
        NfcTapHandshakeManager.setPreferredService(this)
    }

    override fun onPause() {
        NfcTapHandshakeManager.clearPreferredService(this)
        NearbyTransferManager.setAppVisible(false)
        super.onPause()
    }

    override fun onDestroy() {
        reader.shutdownNow()
        super.onDestroy()
    }

    private fun readTap(intent: Intent?) {
        val tag: Tag? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        if (tag == null) {
            // Opened without a tag: leave quietly.
            finish()
            return
        }

        reader.execute {
            val result = TapBeaconReader.read(tag)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    TapReadResult.NotKineto -> {
                        // The tag is not a Kineto phone. Show nothing.
                        finish()
                    }
                    is TapReadResult.Failed -> fail(result.message)
                    is TapReadResult.Ok -> {
                        val offer = result.offer
                        if (!NetworkMonitor(applicationContext).hasLanAddress() ||
                            offer.host.isNullOrBlank() ||
                            offer.port <= 0
                        ) {
                            fail("Connect both phones to Wi-Fi or Hotspot first")
                            return@runOnUiThread
                        }
                        targetOffer = offer
                        // A tap sends only files that still need to go out. SENT and RECEIVED
                        // entries stay in the queue for the PC list but must not be re-sent
                        // without the user choosing them.
                        val queued = TransferQueueRepository.queue.value
                            .filter {
                                QueuedItem.isPending(it.status) ||
                                    it.status == QueuedItem.STATUS_FAILED
                            }
                            .map { it.contentUri }
                        if (queued.isEmpty()) {
                            phase.value = TapPhase.CHOOSE
                        } else {
                            dispatch(queued)
                        }
                    }
                }
            }
        }
    }

    private fun dispatch(uris: List<Uri>) {
        val offer = targetOffer ?: return
        val host = offer.host ?: return
        // NFC tap handshake completed: mark the next session for the Portal Warp.
        if (!AppPreferences.disablePeerShareAnimations.value) {
            PortalWarp.markNfcTap(outgoing = true)
        }
        NearbyTransferService.startIfPermitted(this)
        val accepted = NearbyTransferManager.startTapSendLan(
            context = this,
            peer = LanPeer(id = host, name = offer.name, host = host, port = offer.port),
            uris = uris,
            direction = AppPreferences.flowDirection.value
        )
        if (!accepted) {
            PortalWarp.cancelPending()
            fail("Choose at least one file.")
            return
        }
        started = true
        phase.value = TapPhase.SENDING
    }

    private fun fail(message: String) {
        failure.value = message
        phase.value = TapPhase.FAILED
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        Handler(Looper.getMainLooper()).postDelayed({ if (!started) finish() }, 1600)
    }

}

@Composable
private fun TapPanel(
    phase: TapPhase,
    failure: String?,
    onChoose: () -> Unit,
    onCancel: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val glow = LocalTransferGlowColors.current

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF000000).copy(alpha = 0.60f))
        )
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(glow.capsuleScrim)
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Tap to share",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = when (phase) {
                    TapPhase.READING -> "Reading the other phone…"
                    TapPhase.CHOOSE -> "Nothing is queued yet. Pick what to send."
                    TapPhase.FAILED -> failure ?: "Could not read that tap."
                    TapPhase.SENDING -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = grouped.onPill,
                textAlign = TextAlign.Center
            )
            when (phase) {
                TapPhase.CHOOSE -> Button(
                    onClick = onChoose,
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Choose files") }

                TapPhase.FAILED -> Button(
                    onClick = onCancel,
                    shape = PillShape,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Close") }

                else -> TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}
