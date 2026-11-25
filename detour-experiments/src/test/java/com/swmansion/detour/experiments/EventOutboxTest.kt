package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class EventOutboxTest {

    private data class Item(val id: Int, val at: Long? = null)

    private fun encode(item: Item): JsonElement = JsonObject().apply {
        addProperty("id", item.id)
        item.at?.let { addProperty("at", it) }
    }

    private fun decode(element: JsonElement): Item? {
        val json = element as? JsonObject ?: return null
        return Item(json.get("id").asInt, json.get("at")?.asLong)
    }

    private fun stored(storage: InMemoryStorage, key: String = "outbox"): List<Int> =
        (JsonParser.parseString(storage.store[key] ?: "[]") as JsonArray).map { (it as JsonObject).get("id").asInt }

    private val offline = TransportResult.Failed(retryable = true, error = IOException("offline"))

    private fun TestScope.outbox(
        scope: CoroutineScope = backgroundScope,
        storage: InMemoryStorage? = null,
        batchSize: Int = EventOutbox.MAX_BATCH_SIZE,
        now: () -> Long = { testScheduler.currentTime },
        onSuccess: (Item) -> Unit = {},
        onError: (Throwable, Item) -> Unit = { _, _ -> },
        transport: suspend (List<Item>) -> TransportResult,
    ) = EventOutbox(
        scope = scope,
        transport = transport,
        storage = storage,
        storageKey = "outbox",
        encode = ::encode,
        decode = ::decode,
        batchSize = batchSize,
        timestampOf = { it.at },
        onSuccess = onSuccess,
        onError = onError,
        now = now,
    )

    @Test
    fun `sends an item and empties the stored queue`() = runTest {
        val storage = InMemoryStorage()
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(storage = storage) { sent += it; TransportResult.Sent() }

        outbox.enqueue(Item(1))
        outbox.flush()
        runCurrent()

        assertEquals(listOf(listOf(Item(1))), sent)
        assertEquals(0, outbox.pendingCount)
        assertEquals("[]", storage.store["outbox"])
    }

    @Test
    fun `reads the stored backlog back before it sends`() = runTest {
        val storage = InMemoryStorage(mapOf("outbox" to """[{"id":1},{"id":2}]"""))
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(storage = storage) { sent += it; TransportResult.Sent() }

        outbox.enqueue(Item(3))
        outbox.flush()

        assertEquals(listOf(listOf(Item(1), Item(2), Item(3))), sent)
    }

    @Test
    fun `a stored item it cannot read is dropped`() = runTest {
        val storage = InMemoryStorage(mapOf("outbox" to """[{"id":1},"garbage",{"id":2}]"""))
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(storage = storage) { sent += it; TransportResult.Sent() }

        outbox.flush()

        assertEquals(listOf(listOf(Item(1), Item(2))), sent)
    }

    @Test
    fun `a storage that fails a write does not stop the send`() = runTest {
        val storage = InMemoryStorage().apply { failWrites = true }
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(storage = storage) { sent += it; TransportResult.Sent() }

        outbox.enqueue(Item(1))
        outbox.flush()
        runCurrent()

        assertEquals(listOf(listOf(Item(1))), sent)
    }

    @Test
    fun `an onError that throws still leaves a retry scheduled`() = runTest {
        var online = false
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(onError = { _, _ -> throw IllegalStateException("the app's callback threw") }) {
            if (!online) offline else TransportResult.Sent().also { _ -> sent += it }
        }

        outbox.enqueue(Item(1))
        outbox.flush()

        assertEquals(EventOutbox.BASE_RETRY_MS, outbox.scheduledRetryDelayMs)
        assertEquals(1, outbox.pendingCount)

        online = true
        advanceTimeBy(EventOutbox.BASE_RETRY_MS + 1)
        runCurrent()

        assertEquals(listOf(listOf(Item(1))), sent)
        assertEquals(0, outbox.pendingCount)
    }

    @Test
    fun `an onSuccess that throws does not stop the next batch`() = runTest {
        val sent = mutableListOf<List<Item>>()
        val outbox = outbox(batchSize = 1, onSuccess = { throw IllegalStateException("threw") }) {
            sent += it
            TransportResult.Sent()
        }

        outbox.enqueue(Item(1))
        outbox.enqueue(Item(2))
        outbox.flush()

        assertEquals(listOf(listOf(Item(1)), listOf(Item(2))), sent)
    }

    @Test
    fun `a 4xx answer drops the batch and a 5xx answer keeps it`() = runTest {
        var result: TransportResult = TransportResult.Failed(retryable = false, error = IOException("Failed with status 400"))
        val outbox = outbox { result }

        outbox.enqueue(Item(1))
        outbox.flush()
        assertEquals(0, outbox.pendingCount)
        assertNull(outbox.scheduledRetryDelayMs)

        result = TransportResult.Failed(retryable = true, error = IOException("Failed with status 503"))
        outbox.enqueue(Item(2))
        outbox.flush()
        assertEquals(1, outbox.pendingCount)
        assertEquals(EventOutbox.BASE_RETRY_MS, outbox.scheduledRetryDelayMs)
    }

    @Test
    fun `rejected items go to onError and are not retried`() = runTest {
        val refused = mutableListOf<Pair<String?, Item>>()
        val delivered = mutableListOf<Item>()
        var calls = 0
        val outbox = outbox(onSuccess = { delivered += it }, onError = { e, item -> refused += e.message to item }) {
            calls += 1
            TransportResult.Sent(rejected = listOf(Rejection(1, "bad variant")))
        }

        outbox.enqueue(Item(1))
        outbox.enqueue(Item(2))
        outbox.flush()

        assertEquals(listOf(Item(1)), delivered)
        assertEquals(listOf("bad variant" to Item(2)), refused)
        assertEquals(0, outbox.pendingCount)
        assertEquals(1, calls)
    }

    @Test
    fun `the backoff doubles from 2 s and stops at 5 min`() = runTest {
        val outbox = outbox { offline }
        val delays = mutableListOf<Long?>()

        outbox.enqueue(Item(1))
        outbox.flush()
        repeat(9) {
            delays += outbox.scheduledRetryDelayMs
            advanceTimeBy(outbox.scheduledRetryDelayMs!! + 1)
            runCurrent()
        }

        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 128_000L, 256_000L, 300_000L), delays)
    }

    @Test
    fun `a new item or a flush only persists while a retry is scheduled`() = runTest {
        val storage = InMemoryStorage()
        var calls = 0
        val outbox = outbox(storage = storage) {
            calls += 1
            TransportResult.Failed(retryable = true, error = IOException("Failed with status 429"))
        }

        outbox.enqueue(Item(1))
        outbox.flush()
        assertEquals(1, calls)

        outbox.enqueue(Item(2))
        outbox.flush()
        runCurrent()

        assertEquals(1, calls)
        assertEquals(2, outbox.pendingCount)
        assertEquals(listOf(1, 2), stored(storage))
    }

    @Test
    fun `waits at least as long as Retry-After asks, and at most an hour`() = runTest {
        var retryAfter = 90_000L
        val outbox = outbox {
            TransportResult.Failed(retryable = true, error = IOException("429"), retryAfterMs = retryAfter)
        }

        outbox.enqueue(Item(1))
        outbox.flush()
        assertEquals(90_000L, outbox.scheduledRetryDelayMs)

        retryAfter = 5 * 60 * 60 * 1000L
        advanceTimeBy(90_001)
        runCurrent()
        assertEquals(EventOutbox.MAX_RETRY_AFTER_MS, outbox.scheduledRetryDelayMs)
    }

    @Test
    fun `parses Retry-After as seconds or as an HTTP date`() {
        val now = 1_700_000_000_000L
        assertEquals(120_000L, RetryAfter.parse("120", now))
        assertEquals(0L, RetryAfter.parse("-3", now))
        // 90 s after `now`, which is 2023-11-14T22:13:20Z.
        assertEquals(90_000L, RetryAfter.parse("Tue, 14 Nov 2023 22:14:50 GMT", now))
        assertEquals(0L, RetryAfter.parse("Tue, 14 Nov 2023 22:00:00 GMT", now))
        assertNull(RetryAfter.parse("soon", now))
        assertNull(RetryAfter.parse("", now))
        assertNull(RetryAfter.parse(null, now))
    }

    @Test
    fun `a retry that is due runs on the next flush`() = runTest {
        var clock = 0L
        var online = false
        val outbox = outbox(now = { clock }) { if (online) TransportResult.Sent() else offline }

        outbox.enqueue(Item(1))
        outbox.flush()
        online = true
        // The timer is late, as after a stay in the background, but the clock says it is due.
        clock = EventOutbox.BASE_RETRY_MS + 1
        outbox.flush()

        assertEquals(0, outbox.pendingCount)
        assertNull(outbox.scheduledRetryDelayMs)
    }

    @Test
    fun `stop cancels the retry and sends nothing more`() = runTest {
        var calls = 0
        val outbox = outbox { calls += 1; offline }

        outbox.enqueue(Item(1))
        outbox.flush()
        outbox.stop()
        advanceTimeBy(EventOutbox.MAX_RETRY_AFTER_MS)
        runCurrent()
        outbox.enqueue(Item(2))
        outbox.flush()

        assertNull(outbox.scheduledRetryDelayMs)
        assertEquals(1, calls)
        assertEquals(1, outbox.pendingCount)
    }

    @Test
    fun `clear drops the queue in memory and in storage, and cancels the retry`() = runTest {
        val storage = InMemoryStorage(mapOf("outbox" to """[{"id":1}]"""))
        var calls = 0
        val outbox = outbox(storage = storage) { calls += 1; offline }

        outbox.flush()
        outbox.clear()
        advanceTimeBy(EventOutbox.MAX_RETRY_AFTER_MS)
        runCurrent()

        assertEquals(0, outbox.pendingCount)
        assertFalse(storage.store.containsKey("outbox"))
        assertEquals(1, calls)
    }

    @Test
    fun `drops an item older than seven days, on hydrate and before a send`() = runTest {
        val day = 24 * 60 * 60 * 1000L
        var clock = 8 * day
        val storage = InMemoryStorage(mapOf("outbox" to """[{"id":1,"at":0}]"""))
        val sent = mutableListOf<List<Item>>()
        var online = true
        val outbox = outbox(storage = storage, now = { clock }) { if (online) TransportResult.Sent().also { _ -> sent += it } else offline }

        outbox.enqueue(Item(2, at = 7 * day))
        outbox.flush()

        assertEquals(listOf(listOf(Item(2, at = 7 * day))), sent)
        assertEquals(1, outbox.droppedCount)

        online = false
        outbox.enqueue(Item(3, at = 8 * day))
        outbox.flush()
        clock = 16 * day
        online = true
        outbox.flush()

        assertEquals(0, outbox.pendingCount)
        assertEquals(2, outbox.droppedCount)
        assertEquals(1, sent.size)
    }

    @Test
    fun `keeps the newest 500 items and counts the rest as dropped`() = runTest {
        val outbox = outbox { offline }
        // The first send fails and schedules a retry, so the rest only queue.
        repeat(510) { outbox.enqueue(Item(it)) }
        runCurrent()

        assertEquals(EventOutbox.MAX_QUEUE_SIZE, outbox.pendingCount)
        assertEquals(10, outbox.droppedCount)
    }

    @Test
    fun `sends in batches of the batch size`() = runTest {
        val backlog = JsonArray().apply { repeat(120) { add(JsonObject().apply { add("id", JsonPrimitive(it)) }) } }
        val sizes = mutableListOf<Int>()
        val outbox = outbox(storage = InMemoryStorage(mapOf("outbox" to backlog.toString())), batchSize = 50) {
            sizes += it.size
            TransportResult.Sent()
        }

        outbox.flush()

        assertEquals(listOf(50, 50, 20), sizes)
    }
}
