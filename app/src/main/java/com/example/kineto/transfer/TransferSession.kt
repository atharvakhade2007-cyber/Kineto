package com.example.kineto.transfer

/**
 * A single source of truth for the sharing animation, fed by the phone-to-phone transfer
 * manager and consumed by [DirectionalTransferOverlay]. Both the sender and the receiver
 * publish into the same shape, so the overlay never has to guess.
 *
 * The transport behind the animation can be Wi-Fi-first when the phones are reachable over
 * Wi-Fi, or Nearby Connections as the fallback. NFC is only the tap intro; it does not
 * carry files.
 */
data class TransferSession(
    val id: Long,
    val phase: Phase,
    val direction: TransferFlowDirection,
    val outgoing: Boolean,
    val fileName: String,
    val deviceName: String?,
    val bytes: Long = 0L,
    val total: Long = 0L,
    /** Stable correlation ID shared by the transport, HUD and notifications. */
    val correlationId: String? = null
) {
    enum class Phase { HANDSHAKING, FLOWING, COMPLETED, FAILED }

    val progress: Float
        get() = if (total > 0L) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f

    val isTerminal: Boolean
        get() = phase == Phase.COMPLETED || phase == Phase.FAILED

    val percent: Int
        get() = (progress * 100f).toInt().coerceIn(0, 100)
}
