package com.example.kineto.transfer

import com.example.kineto.model.QueuedItem
import com.example.kineto.nearby.NearbyTransferManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One shared progress row for every direction: Phone <-> PC, PC <-> Phone and
 * Phone <-> Phone. The queue, the nearby manager and the foreground service report
 * here. Notifications and screens only read this list, so progress cannot drift.
 */
data class UnifiedTransfer(
    val key: String,
    val name: String,
    val direction: String,
    val status: Status,
    val bytes: Long,
    val total: Long,
    val speedBps: Long = 0L,
    val etaSeconds: Long = 0L,
    val error: String? = null,
    val canRetry: Boolean = false
) {
    enum class Status { ACTIVE, DONE, FAILED }

    val percent: Int
        get() = if (total > 0L) {
            ((bytes.coerceAtMost(total) * 100L) / total).toInt().coerceIn(0, 100)
        } else {
            0
        }
}

object UnifiedTransfers {

    private const val QUEUE_PREFIX = "q:"
    private const val NEARBY_PREFIX = "n:"

    private val _items = MutableStateFlow<List<UnifiedTransfer>>(emptyList())
    val items: StateFlow<List<UnifiedTransfer>> = _items.asStateFlow()

    @Synchronized
    fun syncQueue(item: QueuedItem) {
        val key = QUEUE_PREFIX + item.id
        val status = when {
            item.status == QueuedItem.STATUS_FAILED -> UnifiedTransfer.Status.FAILED
            QueuedItem.isCompleted(item.status) -> UnifiedTransfer.Status.DONE
            QueuedItem.isActive(item.status) || item.status == QueuedItem.STATUS_PAUSED ->
                UnifiedTransfer.Status.ACTIVE
            else -> null
        }
        if (status == null) {
            removeLocked(key)
            return
        }
        val direction = when {
            item.incoming -> "PC \u2192 Phone"
            item.shared -> "Shared"
            item.source == QueuedItem.SOURCE_PC -> "Phone \u2192 PC"
            else -> "Phone \u2192 Phone"
        }
        val row = UnifiedTransfer(
            key = key,
            name = item.fileName,
            direction = direction,
            status = status,
            bytes = item.bytesTransferred,
            total = item.sizeBytes,
            speedBps = item.speedBps,
            etaSeconds = item.etaSeconds,
            error = item.error,
            canRetry = status == UnifiedTransfer.Status.FAILED
        )
        replaceLocked(row)
    }

    @Synchronized
    fun removeQueue(id: String) {
        removeLocked(QUEUE_PREFIX + id)
    }

    @Synchronized
    fun syncNearby(transfer: NearbyTransferManager.Transfer) {
        val key = NEARBY_PREFIX + transfer.payloadId
        // LAN sends already report per-file progress through the queue row.
        if (transfer.direction == NearbyTransferManager.Direction.SEND &&
            transfer.sourceUri != null &&
            com.example.kineto.repository.TransferQueueRepository.queue.value.any {
                it.contentUri == transfer.sourceUri
            }
        ) {
            removeLocked(key)
            return
        }
        val status = when (transfer.state) {
            NearbyTransferManager.State.ACTIVE -> UnifiedTransfer.Status.ACTIVE
            NearbyTransferManager.State.DONE -> UnifiedTransfer.Status.DONE
            NearbyTransferManager.State.FAILED -> UnifiedTransfer.Status.FAILED
        }
        val direction = if (transfer.direction == NearbyTransferManager.Direction.SEND) {
            "Phone \u2192 Phone"
        } else {
            "Phone \u2192 Phone"
        }
        val row = UnifiedTransfer(
            key = key,
            name = transfer.fileName,
            direction = direction,
            status = status,
            bytes = transfer.bytesTransferred,
            total = transfer.totalBytes,
            speedBps = transfer.speedBps,
            etaSeconds = transfer.etaSeconds,
            error = transfer.note,
            canRetry = status == UnifiedTransfer.Status.FAILED &&
                transfer.direction == NearbyTransferManager.Direction.SEND &&
                transfer.sourceUri != null
        )
        replaceLocked(row)
    }

    @Synchronized
    fun removeNearby(payloadId: Long) {
        removeLocked(NEARBY_PREFIX + payloadId)
    }

    private fun replaceLocked(row: UnifiedTransfer) {
        val current = _items.value
        _items.value = if (current.any { it.key == row.key }) {
            current.map { if (it.key == row.key) row else it }
        } else {
            current + row
        }
    }

    private fun removeLocked(key: String) {
        val current = _items.value
        if (current.none { it.key == key }) return
        _items.value = current.filterNot { it.key == key }
    }
}
