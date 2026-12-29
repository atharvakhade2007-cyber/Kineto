package com.example.kineto.service

import com.example.kineto.transfer.DuplicateChoice
import com.example.kineto.transfer.DuplicatePromptRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.UUID

/**
 * Phone-side Overwrite / Skip / Auto-rename prompt for PC -> phone uploads whose
 * destination name already exists. Unanswered prompts time out to Auto-rename, so a
 * transfer can never hang waiting for a user who is not looking at the phone.
 */
object DuplicateResolutionCoordinator {

    data class Prompt(
        val id: String,
        val name: String,
        val createdAt: Long,
        val expiresAt: Long
    )

    private class Waiter(
        val prompt: Prompt,
        val deferred: CompletableDeferred<DuplicateChoice>
    )

    private val lock = Any()
    private val queue = ArrayDeque<Waiter>()
    private val waiters = HashMap<String, Waiter>()
    private val registry = DuplicatePromptRegistry()

    private val _prompt = MutableStateFlow<Prompt?>(null)
    val prompt: StateFlow<Prompt?> = _prompt.asStateFlow()

    /**
     * Asks the phone user how to handle [name]. Suspends at most the prompt TTL and
     * resolves to [DuplicateChoice.AUTO_RENAME] on timeout or cancellation.
     */
    suspend fun resolve(name: String): DuplicateChoice {
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val info = registry.ask(name, now, id)
        val waiter = Waiter(
            Prompt(id, name, now, info.expiresAt),
            CompletableDeferred()
        )
        synchronized(lock) {
            queue.addLast(waiter)
            waiters[id] = waiter
            publishLocked()
        }
        val remaining = (waiter.prompt.expiresAt - System.currentTimeMillis()).coerceAtLeast(1L)
        val answer = withTimeoutOrNull(remaining) { waiter.deferred.await() }
            ?: DuplicateChoice.AUTO_RENAME
        synchronized(lock) {
            queue.removeAll { it.prompt.id == id }
            waiters.remove(id)
            publishLocked()
        }
        registry.forget(id)
        return answer
    }

    /** Called by the Compose dialog when the user taps a choice. */
    fun decide(id: String, choice: DuplicateChoice) {
        val waiter = synchronized(lock) {
            registry.resolve(id, choice, System.currentTimeMillis())
            val found = waiters[id]
            queue.removeAll { it.prompt.id == id }
            waiters.remove(id)
            publishLocked()
            found
        }
        if (waiter != null) waiter.deferred.complete(choice)
    }

    /** Auto-rename on dialog dismissal or timeout. */
    fun dismiss(id: String) = decide(id, DuplicateChoice.AUTO_RENAME)

    fun clear() {
        val pending = synchronized(lock) {
            val list = waiters.values.toList()
            queue.clear()
            waiters.clear()
            registry.clear()
            publishLocked()
            list
        }
        pending.forEach { it.deferred.complete(DuplicateChoice.AUTO_RENAME) }
    }

    private fun publishLocked() {
        // Let the registry expire old prompts before picking the visible one.
        val now = System.currentTimeMillis()
        registry.expire(now)
        _prompt.value = queue.firstOrNull()?.prompt
    }
}
