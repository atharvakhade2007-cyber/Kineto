package com.example.kineto.model

import android.net.Uri

/**
 * Represents a single file in the share queue.
 * Metadata is extracted via ContentResolver and OpenableColumns from the shared content URI.
 */
data class QueuedItem(
    val id: String = java.util.UUID.randomUUID().toString(),
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val contentUri: Uri,
    val status: String = STATUS_QUEUED
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_SENT = "SENT"
        const val STATUS_RECEIVING = "RECEIVING"
        const val STATUS_RECEIVED = "RECEIVED"
    }
}
