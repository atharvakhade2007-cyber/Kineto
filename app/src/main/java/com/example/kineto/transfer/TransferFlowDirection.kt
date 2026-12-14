package com.example.kineto.transfer

/**
 * The physical direction a file travels between the two phones.
 *
 * The sender pushes the file out through the named edge; the receiver plays the same
 * travel, so the content appears to move across the gap between the devices.
 */
enum class TransferFlowDirection(
    val wire: String,
    val dx: Float,
    val dy: Float,
    val label: String
) {
    LEFT_TO_RIGHT("L2R", 1f, 0f, "Right"),
    RIGHT_TO_LEFT("R2L", -1f, 0f, "Left"),
    BOTTOM_TO_TOP("B2T", 0f, -1f, "Up"),
    TOP_TO_BOTTOM("T2B", 0f, 1f, "Down");

    val isHorizontal: Boolean get() = dy == 0f

    companion object {
        /** Default when the sender does not care: phones are usually stacked vertically. */
        val Default = BOTTOM_TO_TOP

        /** Directions offered in the send sheet. */
        val sendable: List<TransferFlowDirection> =
            listOf(LEFT_TO_RIGHT, RIGHT_TO_LEFT, BOTTOM_TO_TOP)

        fun fromWire(value: String?): TransferFlowDirection =
            values().firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: Default
    }
}
