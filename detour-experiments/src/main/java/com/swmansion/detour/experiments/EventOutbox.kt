package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.swmansion.detour.storage.DetourStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone
import kotlin.math.pow

internal data class Rejection(val index: Int, val error: String)

internal sealed interface TransportResult {
    data class Sent(val rejected: List<Rejection> = emptyList()) : TransportResult

    data class Failed(
        val retryable: Boolean,
        val error: Throwable,
        val retryAfterMs: Long? = null,
    ) : TransportResult
}

internal object RetryAfter {

    // `Retry-After` is either a number of seconds or an HTTP date.
    fun parse(header: String?, now: Long): Long? {
        val value = header?.trim()
        if (value.isNullOrEmpty()) return null
        val seconds = value.toDoubleOrNull()
        if (seconds != null && seconds.isFinite()) return maxOf(0.0, seconds * 1000).toLong()
        val date = try {
            SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("GMT") }
                .parse(value)
        } catch (_: ParseException) {
            null
        } ?: return null
        return maxOf(0L, date.time - now)
    }
}

/**
 * A persistent queue that sends its items in batches, and retries with backoff.
 *
 * Every method must run on [scope]'s dispatcher, which runs one coroutine at a time: the state has
 * no lock of its own. Only [pendingCount] and [droppedCount] may be read from any thread.
 */
internal class EventOutbox<T : Any>(
    private val scope: CoroutineScope,
    private val transport: suspend (List<T>) -> TransportResult,
    private val storage: DetourStorage?,
    private val storageKey: String,
    private val encode: (T) -> JsonElement,
    // Reads a stored item back. `null` leaves it out: a stored item it cannot send is dropped.
    private val decode: (JsonElement) -> T?,
    private val batchSize: Int = MAX_BATCH_SIZE,
    // When the item happened, in ms since the epoch. An item without one never expires.
    private val timestampOf: (T) -> Long? = { null },
    private val onSuccess: (T) -> Unit = {},
    private val onError: (Throwable, T) -> Unit = { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    private val log: ExperimentsLog = ExperimentsLog.SILENT,
) {

    @Volatile
    private var queue: List<T> = emptyList()

    @Volatile
    private var dropped = 0

    private var hydrated = false
    private var stopped = false
    private var clears = 0
    private var inFlight: Deferred<Unit>? = null
    private var consecutiveFailures = 0

    // While a retry is scheduled, nothing else sends: a new item or a foreground only persists.
    private var retryAt: Long? = null
    private var retryJob: Job? = null

    /** The delay of the retry that is scheduled, for tests. */
    internal var scheduledRetryDelayMs: Long? = null
        private set

    // Writes in the order they were made, so an older queue never lands after a newer one.
    private val writes = Mutex()

    private val hydration: Deferred<Unit> = scope.async { readStoredQueue() }

    val pendingCount: Int get() = queue.size

    val droppedCount: Int get() = dropped

    fun enqueue(item: T) {
        if (stopped) return
        var next = queue + item
        if (next.size > MAX_QUEUE_SIZE) {
            dropped += next.size - MAX_QUEUE_SIZE
            next = next.takeLast(MAX_QUEUE_SIZE)
        }
        queue = next
        persist()
        startFlush()
    }

    suspend fun flush() {
        startFlush()?.await()
    }

    // Cancels the retry and sends nothing more. The stored queue stays for the next launch.
    fun stop() {
        if (stopped) return
        stopped = true
        cancelScheduledRetry()
    }

    // Undoes `stop`.
    fun resume() {
        stopped = false
    }

    // Drops every pending item, in memory and in storage, and cancels the retry.
    suspend fun clear() {
        clears += 1
        queue = emptyList()
        consecutiveFailures = 0
        cancelScheduledRetry()
        if (storage != null) writes.withLock { removeStored(storage, storageKey, "[]") }
    }

    private fun startFlush(): Deferred<Unit>? {
        if (stopped) return null
        inFlight?.let { return it }
        retryAt?.let { due ->
            // The timer may be late after a stay in the background, so a due retry runs now.
            if (now() < due) return null
            cancelScheduledRetry()
        }
        val drain = scope.async(start = CoroutineStart.LAZY) {
            try {
                drain()
            } finally {
                inFlight = null
            }
        }
        inFlight = drain
        drain.start()
        return drain
    }

    private fun isFresh(item: T): Boolean {
        val timestamp = timestampOf(item) ?: return true
        return now() - timestamp <= MAX_EVENT_AGE_MS
    }

    private fun dropExpired() {
        val fresh = queue.filter(::isFresh)
        if (fresh.size == queue.size) return
        dropped += queue.size - fresh.size
        queue = fresh
        persist()
    }

    // Writes nothing before the stored queue is read back, or it would overwrite the last backlog.
    private fun persist() {
        if (storage == null || !hydrated || stopped) return
        val snapshot = JsonArray().apply { queue.forEach { add(encode(it)) } }.toString()
        scope.launch {
            writes.withLock {
                // Storage full or unavailable: the in-memory queue still works for this session.
                try {
                    storage.setItem(storageKey, snapshot)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    // A callback that throws must not stop the drain, or no retry would be scheduled.
    private fun report(callback: () -> Unit) {
        try {
            callback()
        } catch (e: Exception) {
            log.warn("An event callback threw: ${e.message}")
        }
    }

    private suspend fun readStoredQueue() {
        if (storage == null) {
            hydrated = true
            return
        }
        val clearsBefore = clears
        try {
            val stored = Json.parse(storage.getItem(storageKey))
            if (stored is JsonArray && clears == clearsBefore) {
                queue = (stored.mapNotNull { decode(it) } + queue).takeLast(MAX_QUEUE_SIZE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unreadable outbox: discard it rather than blocking every future send.
        }
        hydrated = true
        dropExpired()
        persist()
    }

    private fun cancelScheduledRetry() {
        retryJob?.cancel()
        retryJob = null
        retryAt = null
        scheduledRetryDelayMs = null
    }

    private fun scheduleRetry(retryAfterMs: Long?) {
        cancelScheduledRetry()
        val backoff = minOf(
            MAX_RETRY_MS.toDouble(),
            BASE_RETRY_MS * 2.0.pow(maxOf(0, consecutiveFailures - 1)),
        ).toLong()
        val delayMs = minOf(maxOf(backoff, retryAfterMs ?: 0L), MAX_RETRY_AFTER_MS)
        retryAt = now() + delayMs
        scheduledRetryDelayMs = delayMs
        retryJob = scope.launch {
            delay(delayMs)
            retryJob = null
            retryAt = null
            scheduledRetryDelayMs = null
            startFlush()
        }
    }

    private suspend fun drain() {
        hydration.await()

        while (!stopped) {
            dropExpired()
            if (queue.isEmpty()) return
            val batch = queue.take(batchSize)
            val clearsAtSend = clears
            val result = try {
                transport(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                TransportResult.Failed(retryable = true, error = e)
            }
            if (stopped) return

            // By identity: `clear` or the size limit may have removed items while the batch was out.
            val sent = Collections.newSetFromMap(IdentityHashMap<T, Boolean>()).apply { addAll(batch) }
            queue = queue.filterNot { it in sent }

            when (result) {
                is TransportResult.Sent -> {
                    persist()
                    consecutiveFailures = 0
                    val rejections = result.rejected.associate { it.index to it.error }
                    batch.forEachIndexed { index, item ->
                        val error = rejections[index]
                        if (error == null) report { onSuccess(item) }
                        else report { onError(IllegalArgumentException(error), item) }
                    }
                }

                is TransportResult.Failed -> {
                    batch.forEach { item -> report { onError(result.error, item) } }
                    if (!result.retryable) {
                        persist()
                        continue
                    }
                    // Back in front, in the order they were sent, unless the queue was cleared meanwhile.
                    if (clears == clearsAtSend) queue = (batch + queue).takeLast(MAX_QUEUE_SIZE)
                    consecutiveFailures += 1
                    persist()
                    scheduleRetry(result.retryAfterMs)
                    return
                }
            }
        }
    }

    companion object {
        const val MAX_BATCH_SIZE = 50
        const val MAX_QUEUE_SIZE = 500

        // The backend re-dates an event older than this to its arrival time, so it would count as current.
        const val MAX_EVENT_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val BASE_RETRY_MS = 2_000L
        const val MAX_RETRY_MS = 5L * 60 * 1000

        // A `Retry-After` may ask for more than the backoff cap, but not for longer than this.
        const val MAX_RETRY_AFTER_MS = 60L * 60 * 1000

        // DetourStorage.removeItem may be a no-op, so the key is emptied first.
        suspend fun removeStored(storage: DetourStorage, key: String, empty: String) {
            try {
                storage.setItem(key, empty)
                storage.removeItem(key)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
}
