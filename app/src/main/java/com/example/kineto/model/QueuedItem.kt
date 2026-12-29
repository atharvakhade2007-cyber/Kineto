package com.example.kineto.model

import android.net.Uri

/**
 * Represents a single file in the share queue.
 * Metadata is extracted via ContentResolver and OpenableColumns from the shared content URI.
 *
 * Status values: QUEUED, SENDING, PAUSED, COMPLETED, FAILED. Older statuses
 * (DOWNLOADING, SENT, RECEIVING, RECEIVED) stay for queues saved by older builds and
 * for the PC link, and the UI treats them as active or completed where needed.
 */
data class QueuedItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val contentUri: Uri,
    val status: String = STATUS_QUEUED,
    val bytesTransferred: Long = 0L,
    val error: String? = null,
    /** Where the file was shared from: PC browser / PC tab, or phone / phone-to-phone. */
    val source: String = SOURCE_PHONE,
    /** Live transfer speed in bytes per second while active. */
    val speedBps: Long = 0L,
    /** Seconds left for the active transfer, or 0 when unknown. */
    val etaSeconds: Long = 0L,
    /** Shared into Kineto from another app: visible in both the PC and Phone tabs. */
    val shared: Boolean = false,
    /** Shared item already delivered to the PC browser. */
    val pcSent: Boolean = false,
    /** Shared item already delivered to another phone. */
    val phoneSent: Boolean = false,
    /** True for a file coming from the PC browser into this phone. */
    val incoming: Boolean = false,
    /** Partial file kept on this phone so a failed upload can resume. */
    val partialPath: String? = null,
    /** Live loopback preview session for a PC video, when one exists. */
    val previewSessionId: String? = null
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_SENDING = "SENDING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        /** Upload bytes are complete and the file is being written to storage. */
        const val STATUS_SAVING = "SAVING"
        /** File is committed to MediaStore / final location; provider readback running. */
        const val STATUS_COMMITTING = "COMMITTING"
        const val SOURCE_PHONE = "PHONE"
        const val SOURCE_PC = "PC"

        // Older statuses kept for backward compatibility with saved queues and the PC link.
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_SENT = "SENT"
        const val STATUS_RECEIVING = "RECEIVING"
        const val STATUS_RECEIVED = "RECEIVED"

        /** True for an item that is moving right now. */
        fun isActive(status: String): Boolean =
            status == STATUS_SENDING ||
                status == STATUS_DOWNLOADING ||
                status == STATUS_RECEIVING ||
                status == STATUS_SAVING ||
                status == STATUS_COMMITTING

        /** True for an item that is waiting to go out. */
        fun isPending(status: String): Boolean =
            status == STATUS_QUEUED || status == STATUS_PAUSED

        /** True for a finished item that can show a receipt. */
        fun isCompleted(status: String): Boolean =
            status == STATUS_COMPLETED ||
                status == STATUS_SENT ||
                status == STATUS_RECEIVED
    }
}

/** One shared rule for which queue rows an NFC tap or Nearby send may pick up. */
object QueueRules {
    /**
     * Waiting, paused, failed, and SENDING rows that are not moving right now.
     * PC-tab rows are excluded unless they were shared into the phone queue.
     */
    fun nfcSendable(
        queue: List<QueuedItem>,
        activeUris: Set<Uri> = emptySet()
    ): List<QueuedItem> = queue.filter { item ->
        val phoneRow = item.source == QueuedItem.SOURCE_PHONE || item.shared
        if (!phoneRow) return@filter false
        when (item.status) {
            QueuedItem.STATUS_QUEUED,
            QueuedItem.STATUS_PAUSED,
            QueuedItem.STATUS_FAILED -> true
            // SENDING is active only while the manager reports it as moving.
            QueuedItem.STATUS_SENDING -> item.contentUri !in activeUris
            else -> false
        }
    }
}
