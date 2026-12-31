package dev.sorrowrain.maimaidata.services

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** All channels share one score archive. Invalidate the entire player on any binding change. */
internal class SyncGenerations {
    private val lock = Any()
    private var revision = 0L
    private val changes = mutableMapOf<String, Long>()
    private var reset = 0L

    class Ticket internal constructor(
        private val owner: SyncGenerations, private val revision: Long, private val target: String?
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Ticket>

        val batchId = java.util.UUID.randomUUID().toString()

        /** Validate and perform the durable write under the same lock. */
        fun <T> commit(id: String?, write: () -> T): T = synchronized(owner.lock) {
            val key = id?.lowercase()
            val changed = if (key == null) owner.revision else owner.changes[key] ?: 0L
            if (owner.reset > revision || changed > revision || (target != null && target != key)) {
                throw CancellationException("同步已取消")
            }
            write()
        }

        fun check(id: String?) = commit(id) {}
    }

    fun capture(id: String?) = synchronized(lock) { Ticket(this, revision, id?.lowercase()) }

    fun invalidate(id: String?) = synchronized(lock) {
        revision++
        if (id == null) {
            reset = revision
            changes.clear()
        } else {
            changes[id.lowercase()] = revision
        }
    }
}

/** Confined to the store's main dispatcher. The store, not its UI caller, owns the job. */
internal class SyncCoordinator(private val scope: CoroutineScope) {
    val generations = SyncGenerations()
    private var active: Job? = null
    private var target: String? = null
    var mutating = false
        private set
    val busy get() = active?.isCompleted == false || mutating

    suspend fun <T> run(id: String?, binding: Boolean = false, work: suspend () -> T): T {
        if (busy) throw MaimaiAPIException.SyncInProgress()
        if (binding) generations.invalidate(id)
        val ticket = generations.capture(id)
        val task = scope.async(ticket, start = CoroutineStart.LAZY) {
            try {
                currentCoroutineContext().ensureActive()
                work().also { currentCoroutineContext().ensureActive() }
            } finally {
                active = null
                target = null
            }
        }
        active = task
        target = id
        task.start()
        return task.await()
    }

    suspend fun <T> mutate(id: String?, change: suspend () -> T): T {
        if (mutating) throw MaimaiAPIException.SyncInProgress()
        mutating = true
        try {
            val pending = active
            val previousId = target
            val affected = id == null || previousId == null || previousId == id
            generations.invalidate(if (pending != null && previousId == null) null else id)
            if (affected) {
                pending?.cancel()
                pending?.join()
                // A lazy coroutine cancelled before first dispatch never enters its finally block.
                if (active === pending) {
                    active = null
                    target = null
                }
            }
            return change()
        } finally {
            mutating = false
        }
    }
}
