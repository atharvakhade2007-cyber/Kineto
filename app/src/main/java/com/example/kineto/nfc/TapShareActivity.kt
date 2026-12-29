package com.example.kineto.nfc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.kineto.R
import com.example.kineto.model.QueueRules
import com.example.kineto.nearby.NearbyTransferManager
import com.example.kineto.nearby.NearbyTransferService
import com.example.kineto.network.LanPeer
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.prefs.resolveDarkTheme
import com.example.kineto.repository.TransferQueueRepository
import com.example.kineto.transfer.DirectionalTransferOverlay
import com.example.kineto.transfer.PortalWarp
import com.example.kineto.transfer.TransferSession
import com.example.kineto.ui.theme.KinetoTheme
import com.example.kineto.ui.theme.LocalGroupedColors
import com.example.kineto.ui.theme.PillShape
import com.example.kineto.viewmodel.QueueViewModel
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

private enum class TapPhase { READING, WAITING, CHOICE, SENDING, FAILED }

/**
 * The "tap to share" surface.
 *
 * After an NFC tap both phones show the same Send / Receive choice: the phone that
 * dispatches the tag reads this transparent activity, and the other phone is opened by
 * [NfcTapHostApduService]. Choosing Send uses the LAN handshake exchanged over NFC;
 * choosing Receive turns receiving on immediately. Choosing Send closes the picker only
 * after the choice, then runs the transfer HUD.
 */
class TapShareActivity : ComponentActivity() {

    private val viewModel: QueueViewModel by viewModels()
    private val reader = Executors.newSingleThreadExecutor()
    private val phase = mutableStateOf(TapPhase.READING)
    private val failure = mutableStateOf<String?>(null)
    private val waitingForImports = mutableStateOf(false)
    private var started = false
    private var reading = false
    private var dispatched = false
    private var explicitPrompt = false
    private var ownsTapChoice = false
    private var choiceResolved = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (isFinishing || isDestroyed) return@registerForActivityResult
        if (!uris.isNullOrEmpty()) dispatch(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPreferences.ensureLoaded(this)
        TransferQueueRepository.init(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                cancelOwnedTapChoice()
                finish()
            }
        })

        setContent {
            val themeMode by AppPreferences.themeMode.collectAsState()
            val queue by TransferQueueRepository.queue.collectAsState()
            val pendingImports by viewModel.pendingImportCount.collectAsState()
            val transfers by NearbyTransferManager.transfers.collectAsState()
            val peer by NearbyTransferManager.tapPeerOffer.collectAsState()
            KinetoTheme(darkTheme = resolveDarkTheme(themeMode, isSystemInDarkTheme())) {
                LaunchedEffect(peer) {
                    if (!started && phase.value == TapPhase.WAITING && peer != null) {
                        phase.value = TapPhase.CHOICE
                    }
                }
                LaunchedEffect(pendingImports, queue, transfers, waitingForImports.value) {
                    if (waitingForImports.value && pendingImports == 0) {
                        waitingForImports.value = false
                        continueSend()
                    }
                }
                LaunchedEffect(phase.value, explicitPrompt) {
                    if (phase.value != TapPhase.WAITING || !explicitPrompt) return@LaunchedEffect
                    delay(12_000L)
                    if (phase.value == TapPhase.WAITING && !started && !isFinishing) {
                        cancelOwnedTapChoice()
                        fail("Move the phones closer and try again.")
                    }
                }
                LaunchedEffect(started) {
                    if (!started) return@LaunchedEffect
                    // The overlay dismisses the session when the animation is over. The
                    // manager already times out handshakes and stalled transfers, so this
                    // last-resort guard cancels a connection stuck in HANDSHAKING. Do not
                    // put a fixed deadline on FLOWING: large files legitimately take
                    // longer than a couple of minutes.
                    val startedSessionId = NearbyTransferManager.session.value?.id
                    val handshakeDeadline = System.currentTimeMillis() + 140_000L
                    while (true) {
                        val session = NearbyTransferManager.session.value ?: break
                        if (startedSessionId != null && session.id == startedSessionId &&
                            session.phase == TransferSession.Phase.HANDSHAKING &&
                            System.currentTimeMillis() >= handshakeDeadline
                        ) {
                            NearbyTransferManager.cancelActive()
                            NearbyTransferManager.showMessage("The transfer timed out.")
                        }
                        delay(200)
                    }
                    if (!isFinishing && !isDestroyed) finish()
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
                            peerName = peer?.name,
                            preparing = waitingForImports.value,
                            onSend = { onSendChosen() },
                            onReceive = { onReceiveChosen() },
                            onCancel = {
                                cancelOwnedTapChoice()
                                finish()
                            }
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
        if (started) return
        if (intent.action == ACTION_TAP_CHOICE) {
            setupExplicitPrompt()
        } else if (!reading) {
            readTap(intent)
        }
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
        dispatched = true
        reading = false
        mainHandler.removeCallbacksAndMessages(null)
        reader.shutdownNow()
        super.onDestroy()
    }

    private fun setupExplicitPrompt() {
        if (started || dispatched || isFinishing || isDestroyed) return
        explicitPrompt = true
        ownsTapChoice = true
        if (!NearbyTransferManager.isTapChoicePending()) {
            NearbyTransferManager.markTapChoicePending()
        }
        phase.value = if (NearbyTransferManager.tapPeerOffer.value != null) {
            TapPhase.CHOICE
        } else {
            TapPhase.WAITING
        }
    }

    private fun readTap(intent: Intent?) {
        if (intent?.action == ACTION_TAP_CHOICE) {
            setupExplicitPrompt()
            return
        }
        if (reading || dispatched || started || isFinishing || isDestroyed) return
        // Kineto's foreground reader mode already owns this tap; do not steal it.
        // When Kineto's main screen is in front without reader mode armed, finish
        // quietly so the in-app screen handles the user's action.
        if (NfcTapHandshakeManager.readerActive || NfcTapHandshakeManager.isMainVisible()) {
            finish()
            return
        }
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

        ownsTapChoice = true
        reading = true
        phase.value = TapPhase.READING
        reader.execute {
            // Have our own Wi-Fi handshake ready so the phone emulating the tag can
            // also choose Send, then read its handshake and write ours to it.
            val localOffer = runCatching {
                NearbyTransferManager.prepareTapOffer(
                    context = applicationContext,
                    waitForServer = true,
                    autoAdvertiseLan = false,
                    serverWaitMs = 1_200L
                )
            }.getOrNull()
            val result = runCatching { TapBeaconReader.read(tag, localOffer) }
                .getOrElse { error ->
                    TapReadResult.Failed(error.message ?: "Could not read that tap.")
                }
            runOnUiThread {
                reading = false
                if (isFinishing || isDestroyed || dispatched) return@runOnUiThread
                when (result) {
                    TapReadResult.NotKineto -> {
                        // The tag is not a Kineto phone. Clean up and show nothing.
                        cancelOwnedTapChoice()
                        finish()
                    }
                    is TapReadResult.Failed -> fail(result.message)
                    is TapReadResult.Ok -> {
                        NearbyTransferManager.setTapPeerOffer(
                            name = result.offer.name,
                            host = result.offer.host,
                            port = result.offer.port,
                            nonce = result.offer.nonce
                        )
                        phase.value = TapPhase.CHOICE
                    }
                }
            }
        }
    }

    private fun onSendChosen() {
        if (started || dispatched || waitingForImports.value || isFinishing) return
        if (viewModel.pendingImportCount.value > 0) {
            waitingForImports.value = true
            return
        }
        continueSend()
    }

    private fun continueSend() {
        if (started || dispatched || isFinishing || isDestroyed) return
        val activeUris = NearbyTransferManager.transfers.value
            .filter { it.state == NearbyTransferManager.State.ACTIVE }
            .mapNotNull { it.sourceUri }
            .toSet()
        val sendable = QueueRules.nfcSendable(
            TransferQueueRepository.queue.value,
            activeUris
        )
        if (sendable.isEmpty()) {
            filePicker.launch(arrayOf("*/*"))
        } else {
            dispatch(sendable.map { it.contentUri })
        }
    }

    private fun dispatch(uris: List<Uri>) {
        if (dispatched || started || isFinishing || isDestroyed) return
        if (uris.isEmpty()) {
            fail("Choose at least one file.")
            return
        }
        val peer = NearbyTransferManager.tapPeerOffer.value
        val host = peer?.host?.takeIf { it.isNotBlank() }
        if (peer == null || host == null || peer.port <= 0) {
            fail("Connect both phones to Wi-Fi or Hotspot, then tap again.")
            return
        }
        dispatched = true
        // NFC tap handshake completed: mark the next session for the Portal Warp.
        if (!AppPreferences.disablePeerShareAnimations.value) {
            PortalWarp.markNfcTap(outgoing = true)
        }
        if (!NearbyTransferService.startIfPermitted(this)) {
            // The manager retries the foreground start from a visible window; the LAN
            // server service remains the actual receiver transport meanwhile.
            Log.w("TapShare", "Foreground service start deferred")
        }
        val direction = AppPreferences.flowDirection.value
        val accepted = NearbyTransferManager.startTapSendLan(
            context = this,
            peer = LanPeer(
                id = host,
                name = peer.name,
                host = host,
                port = peer.port
            ),
            uris = uris,
            direction = direction,
            nonce = peer.nonce
        )
        if (!accepted) {
            PortalWarp.cancelPending()
            fail("Choose at least one file.")
            return
        }
        NearbyTransferManager.resolveTapChoiceForSend(this)
        ownsTapChoice = false
        choiceResolved = true
        started = true
        phase.value = TapPhase.SENDING
    }

    private fun onReceiveChosen() {
        if (started || dispatched || isFinishing || isDestroyed) return
        ownsTapChoice = false
        choiceResolved = true
        NearbyTransferManager.onTapReceiveChosen(this)
        finish()
    }

    private fun cancelOwnedTapChoice() {
        if (choiceResolved || !ownsTapChoice) return
        ownsTapChoice = false
        NearbyTransferManager.cancelTapChoice(this)
    }

    private fun fail(message: String) {
        if (isFinishing || isDestroyed) return
        failure.value = message
        phase.value = TapPhase.FAILED
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        mainHandler.postDelayed({
            if (!started && !isFinishing && !isDestroyed) finish()
        }, 1600)
    }

    companion object {
        const val ACTION_TAP_CHOICE = "com.example.kineto.nfc.action.TAP_CHOICE"

        /** Opens the shared Send / Receive choice from the HCE responder side. */
        fun showChoice(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, TapShareActivity::class.java)
                .setAction(ACTION_TAP_CHOICE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { app.startActivity(intent) }
                .onFailure { Log.w("TapShare", "Could not show tap choice", it) }
        }
    }
}

@Composable
private fun TapPanel(
    phase: TapPhase,
    failure: String?,
    peerName: String?,
    preparing: Boolean,
    onSend: () -> Unit,
    onReceive: () -> Unit,
    onCancel: () -> Unit
) {
    val grouped = LocalGroupedColors.current
    val panelShape = RoundedCornerShape(24.dp)

    // Static OLED panel: same #000000 / #121214 / #27272A language as the QR Code and
    // Hotspot sheets. It has no entry or exit motion and is never hidden by Remove
    // sharing animations; that switch only controls the transfer animation behind it.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF000000).copy(alpha = 0.60f))
        )
        Column(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(panelShape)
                .background(Color(0xFF121214))
                .border(1.dp, Color(0xFF27272A), panelShape)
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_stat_kineto),
                contentDescription = "Kineto",
                modifier = Modifier.size(44.dp),
                colorFilter = ColorFilter.tint(Color.White)
            )
            Text(
                text = "Kineto",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Tap to share",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = Color.White.copy(alpha = 0.90f),
                textAlign = TextAlign.Center
            )
            Text(
                text = when (phase) {
                    TapPhase.READING -> "Reading the other phone…"
                    TapPhase.WAITING -> "Hold the phones together…"
                    TapPhase.CHOICE -> if (preparing) {
                        "Preparing files…"
                    } else {
                        "Send or receive with ${peerName ?: "the other phone"}."
                    }
                    TapPhase.FAILED -> failure ?: "Could not read that tap."
                    TapPhase.SENDING -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = grouped.onPill,
                textAlign = TextAlign.Center
            )
            when (phase) {
                TapPhase.CHOICE -> {
                    Button(
                        onClick = onSend,
                        shape = PillShape,
                        enabled = !preparing,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Send") }
                    Button(
                        onClick = onReceive,
                        shape = PillShape,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Receive") }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }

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