package com.example.kineto.ui.components

import android.net.Uri
import android.provider.Settings
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.example.kineto.network.LanDiscovery
import com.example.kineto.network.LanPeer
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import com.example.kineto.prefs.AppPreferences
import com.example.kineto.ui.theme.AppMotion
import com.example.kineto.ui.theme.CopperAccentDark
import com.example.kineto.ui.theme.DarkCanvas
import com.example.kineto.ui.theme.DarkHairline
import com.example.kineto.ui.theme.DarkInk
import com.example.kineto.ui.theme.DarkInkMuted
import com.example.kineto.ui.theme.DarkInkSecondary
import com.example.kineto.ui.theme.DarkRaised
import com.example.kineto.ui.theme.DarkSurface

/** What a Kineto pairing code carries: the same handshake fields as an NFC tap. */
data class QrOffer(
    val name: String,
    val host: String,
    val port: Int,
    val instanceId: String = "",
    val nonce: String = ""
)

/**
 * Phone-to-phone pairing with a QR code.
 *
 * The code carries the same handshake fields as an NFC tap: address, port, name, the
 * app instance ID and a one-time nonce. The scanner reads the full camera frame with
 * ML Kit, so any Kineto code in view connects at once.
 */
object QrPair {

    /** What the receiving phone puts in its code. */
    fun encode(
        peer: LanPeer,
        instanceId: String = LanDiscovery.instanceId,
        nonce: String = ""
    ): String =
        "kineto://pair?ip=" + Uri.encode(peer.host) +
            "&port=" + peer.port +
            "&name=" + Uri.encode(peer.name) +
            "&id=" + Uri.encode(instanceId) +
            "&nonce=" + Uri.encode(nonce)

    /**
     * Reads a Kineto pairing code. Accepts kineto://pair links, plain
     * http://<ip>:<port>?pin=... links, and the JSON beacon used by NFC taps.
     */
    fun parse(text: String): QrOffer? {
        val raw = text.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("{")) return parseJson(raw)
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        return when {
            scheme == "kineto" && uri.host.equals("pair", ignoreCase = true) -> {
                val host = (uri.getQueryParameter("ip")
                    ?: uri.getQueryParameter("host"))
                    ?.trim()?.takeIf { it.isNotBlank() } ?: return null
                val port = uri.getQueryParameter("port")?.toIntOrNull()
                    ?.takeIf { it in 1..65535 } ?: LanDiscovery.LAN_PORT
                val name = (uri.getQueryParameter("name")
                    ?: uri.getQueryParameter("d"))
                    ?.trim()?.takeIf { it.isNotBlank() } ?: "Kineto phone"
                QrOffer(
                    name = name,
                    host = host,
                    port = port,
                    instanceId = (uri.getQueryParameter("id")
                        ?: uri.getQueryParameter("instanceId")).orEmpty(),
                    nonce = uri.getQueryParameter("nonce").orEmpty()
                )
            }

            scheme == "http" || scheme == "https" -> {
                val host = uri.host?.trim()?.takeIf { it.isNotBlank() } ?: return null
                val port = uri.port.takeIf { it in 1..65535 } ?: LanDiscovery.LAN_PORT
                val name = uri.getQueryParameter("name")?.trim()
                    ?.takeIf { it.isNotBlank() } ?: "Kineto phone"
                QrOffer(
                    name = name,
                    host = host,
                    port = port,
                    instanceId = uri.getQueryParameter("id").orEmpty(),
                    nonce = uri.getQueryParameter("nonce").orEmpty()
                )
            }

            else -> null
        }
    }

    private fun parseJson(raw: String): QrOffer? = runCatching {
        val obj = JSONObject(raw)
        val host = (obj.optString("ip").ifBlank { obj.optString("host") })
            .trim().takeIf { it.isNotBlank() } ?: return null
        val port = obj.optInt("port", LanDiscovery.LAN_PORT)
            .takeIf { it in 1..65535 } ?: LanDiscovery.LAN_PORT
        val name = (obj.optString("d").ifBlank { obj.optString("name") })
            .trim().takeIf { it.isNotBlank() } ?: "Kineto phone"
        QrOffer(
            name = name,
            host = host,
            port = port,
            instanceId = obj.optString("id").ifBlank { obj.optString("instanceId") },
            nonce = obj.optString("nonce")
        )
    }.getOrNull()
}

/**
 * Full-frame camera scanner. The whole uncropped frame goes to ML Kit, so a code near
 * the edge still locks on. The dark overlay and blue brackets are only a visual guide.
 */
@Composable
fun QrScannerView(
    modifier: Modifier = Modifier,
    onCode: (String) -> Unit,
    onError: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val fired = remember { AtomicBoolean(false) }
    val scanner = remember {
        val options = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        BarcodeScanning.getClient(options)
    }
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var torchOn by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    // Corner bracket lock & collapse: set when a valid Kineto code is found.
    var pendingCode by remember { mutableStateOf<String?>(null) }
    val lockAnim = remember { Animatable(0f) }
    val collapseAnim = remember { Animatable(0f) }
    val onCodeState = androidx.compose.runtime.rememberUpdatedState(onCode)

    // Snap the four corner brackets inward, collapse them to the center, then hand
    // the scanned code to the caller. One-shot, never a looping radar.
    LaunchedEffect(pendingCode) {
        val code = pendingCode ?: return@LaunchedEffect
        if (AppPreferences.disablePeerShareAnimations.value) {
            lockAnim.snapTo(1f)
            collapseAnim.snapTo(1f)
            onCodeState.value(code)
            return@LaunchedEffect
        }
        lockAnim.animateTo(1f, tween(durationMillis = 170))
        collapseAnim.animateTo(1f, tween(durationMillis = 230))
        onCodeState.value(code)
    }

    DisposableEffect(Unit) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    val mediaImage = imageProxy.image
                    if (mediaImage == null) {
                        imageProxy.close()
                        return@setAnalyzer
                    }
                    val input = InputImage.fromMediaImage(
                        mediaImage,
                        imageProxy.imageInfo.rotationDegrees
                    )
                    scanner.process(input)
                        .addOnSuccessListener { barcodes ->
                            if (fired.get()) return@addOnSuccessListener
                            val raw = barcodes.firstNotNullOfOrNull { it.rawValue }
                                ?: return@addOnSuccessListener
                            // Only a valid Kineto code fires, so a random QR never stops
                            // the scanner with a false error.
                            if (QrPair.parse(raw) != null && fired.compareAndSet(false, true)) {
                                mainExecutor.execute { pendingCode = raw }
                            }
                        }
                        .addOnCompleteListener { imageProxy.close() }
                }
                provider.unbindAll()
                val camera = provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                hasTorch = camera.cameraInfo.hasFlashUnit()
                cameraControl = camera.cameraControl
            } catch (e: SecurityException) {
                mainExecutor.execute {
                    onError("Camera permission is needed to scan a QR code.")
                }
            } catch (e: Exception) {
                mainExecutor.execute { onError("Could not open the camera.") }
            }
        }, mainExecutor)
        onDispose {
            runCatching {
                if (providerFuture.isDone) providerFuture.get().unbindAll()
            }
            analysisExecutor.shutdown()
            scanner.close()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )
        // Dark scrim with a clear center window, plus four L-shaped copper corner
        // brackets. On a valid code the brackets snap inward, then collapse to center.
        val lock = lockAnim.value
        val collapse = collapseAnim.value
        Canvas(modifier = Modifier.fillMaxSize()) {
            val window = minOf(size.width, size.height) * 0.68f
            val left = (size.width - window) / 2f
            val top = (size.height - window) / 2f
            val right = left + window
            val bottom = top + window
            val centerX = size.width / 2f
            val centerY = size.height / 2f

            // Scrim fades away as the brackets collapse toward the center.
            val path = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(0f, 0f, size.width, size.height))
                addRoundRect(
                    RoundRect(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        cornerRadius = CornerRadius(24.dp.toPx())
                    )
                )
            }
            drawPath(path, DarkCanvas.copy(alpha = 0.55f * (1f - collapse)))

            // Lock pulls each corner 10 dp inward. Collapse shrinks the whole square
            // toward the center and fades the strokes out.
            val inset = 10.dp.toPx() * lock
            val shrink = 0.58f * collapse
            fun map(x: Float, y: Float): Offset {
                val sx = centerX + (x - centerX) * (1f - shrink)
                val sy = centerY + (y - centerY) * (1f - shrink)
                return Offset(sx, sy)
            }
            val l = left + inset
            val t = top + inset
            val r = right - inset
            val b = bottom - inset
            val bracket = (30.dp.toPx() - 6.dp.toPx() * lock).coerceAtLeast(8.dp.toPx())
            val stroke = 4.dp.toPx() + 1.5.dp.toPx() * lock
            val alpha = (1f - collapse).coerceIn(0f, 1f)
            val color = DarkInk.copy(alpha = alpha)
            val accent = CopperAccentDark.copy(alpha = alpha)
            fun line(start: Offset, end: Offset, tint: Color = color) {
                drawLine(
                    brush = androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(color, tint),
                        start = start,
                        end = end
                    ),
                    start = start,
                    end = end,
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
            }
            if (alpha <= 0.01f) return@Canvas
            // Top-left
            line(map(l, t + bracket), map(l, t), accent)
            line(map(l, t), map(l + bracket, t), accent)
            // Top-right
            line(map(r - bracket, t), map(r, t), accent)
            line(map(r, t), map(r, t + bracket), accent)
            // Bottom-left
            line(map(l, b - bracket), map(l, b), accent)
            line(map(l, b), map(l + bracket, b), accent)
            // Bottom-right
            line(map(r - bracket, b), map(r, b), accent)
            line(map(r, b), map(r, b - bracket), accent)
        }
        // Torch control: torch glyph over a vertical sliding thumb. Off = thumb low
        // and grey; on = thumb up and highlighted. Missing flash or a camera bind
        // failure leaves the control disabled and labelled "No flash".
        val reduceMotion = remember(context) {
            runCatching {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f
                ) == 0f
            }.getOrDefault(false)
        }
        TorchSlider(
            torchOn = torchOn,
            enabled = hasTorch && cameraControl != null,
            reduceMotion = reduceMotion,
            onToggle = {
                val control = cameraControl
                if (control != null && hasTorch) {
                    val next = !torchOn
                    val ok = runCatching { control.enableTorch(next) }.isSuccess
                    if (ok) torchOn = next
                }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 36.dp)
        )
    }
}

/**
 * Torch toggle with a torch glyph and a vertical sliding thumb. Off is low and grey,
 * on is up and white. Press feedback squashes to 0.97 and settles back; with system
 * animations off (reduced motion) both the thumb travel and the press scale snap.
 */
@Composable
private fun TorchSlider(
    torchOn: Boolean,
    enabled: Boolean,
    reduceMotion: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    // Track is 30x58 dp with 5 dp padding; the 20 dp thumb travels 28 dp.
    val travelPx = with(density) { 28.dp.toPx() }
    val thumbOffset by animateFloatAsState(
        targetValue = if (torchOn) 0f else travelPx,
        animationSpec = if (reduceMotion) snap() else AppMotion.bouncy,
        label = "torch-thumb"
    )
    val interaction = remember { MutableInteractionSource() }
    val active = enabled && torchOn
    val glyphTint = when {
        !enabled -> DarkInkMuted
        active -> CopperAccentDark
        else -> DarkInkSecondary
    }
    val trackBorder = when {
        !enabled -> DarkRaised
        active -> CopperAccentDark
        else -> DarkHairline
    }
    val thumbTint = when {
        !enabled -> DarkInkMuted
        active -> CopperAccentDark
        else -> DarkInkSecondary
    }
    val pressModifier = if (reduceMotion) {
        Modifier
    } else {
        Modifier.pressBounce(interaction, pressedScale = 0.97f)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(28.dp))
            .background(DarkCanvas.copy(alpha = 0.90f))
            .border(1.dp, DarkHairline, RoundedCornerShape(28.dp))
            .then(pressModifier)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = onToggle
            )
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .semantics {
                contentDescription = when {
                    !enabled -> "Torch unavailable, no flash"
                    torchOn -> "Torch on"
                    else -> "Torch off"
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Canvas(Modifier.size(22.dp)) {
            val bolt = Path().apply {
                moveTo(size.width * 0.60f, 0f)
                lineTo(size.width * 0.20f, size.height * 0.56f)
                lineTo(size.width * 0.46f, size.height * 0.56f)
                lineTo(size.width * 0.38f, size.height)
                lineTo(size.width * 0.80f, size.height * 0.42f)
                lineTo(size.width * 0.52f, size.height * 0.42f)
                close()
            }
            drawPath(bolt, glyphTint)
        }
        Box(
            modifier = Modifier
                .width(30.dp)
                .height(58.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(DarkSurface)
                .border(1.dp, trackBorder, RoundedCornerShape(15.dp))
                .padding(5.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { translationY = thumbOffset }
                    .clip(RoundedCornerShape(10.dp))
                    .background(thumbTint)
            )
        }
        if (!enabled) {
            Text(
                text = "No flash",
                style = MaterialTheme.typography.labelSmall,
                color = DarkInkSecondary
            )
        }
    }
}
