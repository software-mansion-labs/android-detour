package com.swmansion.detour.experiments

import com.google.gson.JsonObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The names and the reasons are those of the React Native SDK's `__tests__/eventNames.test.ts`.
@OptIn(ExperimentalCoroutinesApi::class)
class EventNamesTest {

    private val patternProblem = "event names must match ^[a-z0-9_]{1,64}$"
    private val prefixProblem = "the af_ and dt_ prefixes are reserved"
    private val reservedProblem = "this name is reserved for Detour"

    @Test
    fun `accepts a valid name`() {
        for (name in listOf("purchase", "level_complete", "a", "x".repeat(64), "step_2", "app_open")) {
            assertNull(name, eventNameProblem(name))
        }
    }

    @Test
    fun `refuses a name outside the pattern`() {
        for (name in listOf("", "Level", "level-complete", "level complete", "x".repeat(65), "zażółć")) {
            assertEquals(name, patternProblem, eventNameProblem(name))
        }
    }

    @Test
    fun `refuses the reserved prefixes`() {
        for (name in listOf("af_install", "dt_click", "af_")) {
            assertEquals(name, prefixProblem, eventNameProblem(name))
        }
    }

    @Test
    fun `refuses the reserved name`() {
        assertEquals(reservedProblem, eventNameProblem("opened_via_universal_link"))
    }

    private data class SinkWithoutNetwork(val sink: EventSink, val sends: List<List<JsonObject>>)

    private fun TestScope.sinkWithoutNetwork(): SinkWithoutNetwork {
        val sends = mutableListOf<List<JsonObject>>()
        val sink = EventSink(
            scope = backgroundScope,
            storage = null,
            endpoints = ExperimentsEndpoints(BASE_URL),
            send = { _, events ->
                sends += events
                TransportResult.Sent()
            },
            deviceId = { TEST_DEVICE_ID },
            sendsDevEvents = true,
            attributes = { DeviceAttributes(platform = "android") },
            now = { testScheduler.currentTime },
            log = ExperimentsLog.SILENT,
        )
        return SinkWithoutNetwork(sink, sends)
    }

    private fun outcome(metric: String) = DetourOutcomeEvent(
        experimentKey = "promo",
        variant = "A",
        source = DetourAssignmentSource.REMOTE,
        timestamp = 0L,
        metric = metric,
        value = null,
        step = null,
        isDev = false,
    )

    @Test
    fun `the sink drops a refused metric before it is queued`() = runTest {
        for (metric in listOf("af_purchase", "dt_purchase", "opened_via_universal_link", "Purchase")) {
            val (sink, sends) = sinkWithoutNetwork()

            sink.log(outcome(metric))
            assertEquals(metric, 0, sink.pendingCount)
            sink.flush()
            runCurrent()

            assertTrue(metric, sends.isEmpty())
        }
    }

    @Test
    fun `the sink queues a valid metric`() = runTest {
        val sink = sinkWithoutNetwork().sink

        sink.log(outcome("purchase"))

        assertEquals(1, sink.pendingCount)
    }
}
