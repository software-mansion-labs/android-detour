package com.swmansion.detour.experiments

import com.swmansion.detour.storage.DetourStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

@OptIn(ExperimentalCoroutinesApi::class)
class RuntimeTest {

    private val promo = DetourExperiment(key = "promo", metrics = listOf("purchase"))
    private val darkMode = DetourFlag(key = "dark_mode")
    private val configKey = "detour-experiments:remote_config:app-1"

    private class Harness(
        val runtime: ExperimentsRuntime,
        val backend: FakeBackend,
        val storage: InMemoryStorage,
        val foreground: MutableList<() -> Unit>,
    )

    private fun TestScope.harness(
        config: DetourExperimentsConfig = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1"),
        backend: FakeBackend = FakeBackend(),
        storage: InMemoryStorage = InMemoryStorage(),
        debuggable: Boolean = false,
        io: CoroutineDispatcher? = null,
        deviceId: suspend () -> String = { TEST_DEVICE_ID },
        start: Boolean = true,
        readsThrough: DetourStorage = storage,
    ): Harness {
        val foreground = mutableListOf<() -> Unit>()
        val env = environment(backend, readsThrough, foreground, debuggable, io, deviceId)
        val runtime = ExperimentsRuntime(config.copy(registry = listOf(promo, darkMode)), env)
        if (start) runtime.start()
        return Harness(runtime, backend, storage, foreground)
    }

    private fun TestScope.environment(
        backend: FakeBackend,
        storage: DetourStorage,
        foreground: MutableList<() -> Unit> = mutableListOf(),
        debuggable: Boolean = false,
        io: CoroutineDispatcher? = null,
        deviceId: suspend () -> String = { TEST_DEVICE_ID },
    ): ExperimentsEnvironment {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return ExperimentsEnvironment(
            dispatcher = dispatcher,
            io = io ?: dispatcher,
            http = backend.client,
            baseUrl = BASE_URL,
            storage = storage,
            deviceId = deviceId,
            attributes = { DeviceAttributes(platform = "android", osVersion = "14", locale = "pl-PL", appVersion = "2.1.0") },
            debuggable = debuggable,
            now = { 1_700_000_000_000L + testScheduler.currentTime },
            subscribeForeground = { callback ->
                foreground += callback
                ({ foreground.remove(callback) })
            },
        )
    }

    // Answers a read of `gatedKey` only once `gate` opens, with the value stored when the read began.
    private class SlowReadStorage(private val inner: InMemoryStorage, private val gatedKey: String) : DetourStorage {
        val gate = CompletableDeferred<Unit>()

        override suspend fun getItem(key: String): String? {
            val value = inner.getItem(key)
            if (key == gatedKey) gate.await()
            return value
        }

        override suspend fun setItem(key: String, value: String) = inner.setItem(key, value)

        override suspend fun removeItem(key: String) = inner.removeItem(key)
    }

    @After
    fun resetSingleton() = DetourExperiments.resetForTests()

    private fun backendWith(experiments: String = "{}", flags: String = "{}") = FakeBackend().apply {
        remoteConfig = FakeBackend.Reply(200, remoteConfigJson(2, experiments, flags))
    }

    @Test
    fun `isReady is false until the session starts`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))

        assertFalse(h.runtime.experiment(promo).isResolved)

        advanceUntilIdle()

        assertTrue(h.runtime.experiment(promo).isResolved)
        assertEquals("B", h.runtime.experiment(promo).variant)
    }

    @Test
    fun `a read before ready gets the default, and its exposure is sent against the final variant`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))

        val early = h.runtime.experiment(promo)
        advanceUntilIdle()

        assertEquals("A", early.variant)
        assertEquals(DetourAssignmentSource.DEFAULT, early.source)
        val exposures = h.backend.posted("/api/experiments/exposures")
        assertEquals(1, exposures.size)
        val exposure = exposures.single()
        assertEquals("exposure", exposure.get("type").asString)
        assertEquals("promo", exposure.get("experimentKey").asString)
        assertEquals("B", exposure.get("variant").asString)
        assertEquals("remote", exposure.get("source").asString)
        assertEquals("2", exposure.get("configVersion").toString())
        assertEquals(TEST_DEVICE_ID, exposure.get("deviceId").asString)
        assertEquals("android", exposure.get("platform").asString)
        assertEquals("14", exposure.get("osVersion").asString)
        assertEquals("pl-PL", exposure.get("locale").asString)
        assertEquals("2.1.0", exposure.get("appVersion").asString)
        assertTrue(exposure.get("id").asString.matches(Regex("[0-9a-f-]{36}")))
        assertNull(exposure.get("isDev"))
    }

    @Test
    fun `an exposure is sent once per variant and source in a launch`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))
        advanceUntilIdle()

        repeat(3) { h.runtime.experiment(promo).logExposure() }
        advanceUntilIdle()

        assertEquals(1, h.backend.posted("/api/experiments/exposures").size)
    }

    @Test
    fun `sources other than remote and devOverride send no exposure`() = runTest {
        // Paused, outside the rollout, and no rule at all.
        val h = harness(
            backend = backendWith(
                """{"promo":${ruleJson("B", rollout = 0)}}""",
                """{"dark_mode":{"status":"paused","enabled":false,"rolloutPercent":100,"variants":["A","B"],"winner":null}}""",
            ),
        )
        advanceUntilIdle()

        assertEquals(DetourAssignmentSource.NOT_ENROLLED, h.runtime.experiment(promo).source)
        assertEquals(DetourAssignmentSource.PAUSED, h.runtime.flag(darkMode).source)
        assertEquals(DetourAssignmentSource.DEFAULT, h.runtime.experiment(DetourExperiment("other")).source)
        advanceUntilIdle()

        assertEquals(0, h.backend.count("/exposures"))
    }

    @Test
    fun `a manual exposure is sent only by logExposure`() = runTest {
        val manual = DetourFlag(key = "dark_mode", exposure = DetourExposureMode.MANUAL)
        val h = harness(backend = backendWith(flags = """{"dark_mode":${ruleJson("B")}}"""))
        advanceUntilIdle()

        val result = h.runtime.flag(manual)
        advanceUntilIdle()
        assertTrue(result.isEnabled)
        assertEquals(0, h.backend.count("/exposures"))

        result.logExposure()
        advanceUntilIdle()
        assertEquals(1, h.backend.count("/exposures"))
    }

    @Test
    fun `outcomes are sent as Detour App Events`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))
        advanceUntilIdle()

        val result = h.runtime.experiment(promo)
        result.logOutcome("purchase", value = 9.5, step = 2)
        result.logOutcome("Purchase!")
        result.logOutcome("purchase", value = Double.NaN)
        result.logOutcome("purchase", step = 51)
        result.logOutcome("  ")
        advanceUntilIdle()

        val outcome = h.backend.posted("/api/analytics/event").single()
        assertEquals("purchase", outcome.get("event_name").asString)
        assertEquals("android", outcome.get("platform").asString)
        assertEquals(TEST_DEVICE_ID, outcome.get("device_id").asString)
        assertTrue(outcome.get("event_id").asString.matches(Regex("[0-9a-f-]{36}")))
        assertTrue(outcome.get("timestamp").asString.matches(Regex("""\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z""")))
        assertEquals(Fixtures.json("""{"experimentKey":"promo","variant":"B","value":9.5,"step":2}"""), outcome.get("data"))
    }

    @Test
    fun `an outcome on a result read before ready is logged against the final variant`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))

        val early = h.runtime.experiment(promo)
        advanceUntilIdle()
        early.logOutcome("purchase")
        advanceUntilIdle()

        assertEquals("A", early.variant)
        val outcome = h.backend.posted("/api/analytics/event").single()
        assertEquals("B", outcome.getAsJsonObject("data").get("variant").asString)
    }

    @Test
    fun `while disabled nothing is stored, fetched or sent`() = runTest {
        val h = harness(
            config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", enabled = false),
            backend = backendWith("""{"promo":${ruleJson("B")}}"""),
        )

        val result = h.runtime.experiment(promo)
        result.logOutcome("purchase")
        h.runtime.flag(darkMode).logExposure()
        val refresh = h.runtime.refreshRemoteConfig()
        h.runtime.flush()
        advanceTimeBy(60 * 60 * 1000L)
        advanceUntilIdle()

        assertTrue(result.isResolved)
        assertEquals("A", result.variant)
        assertEquals(DetourAssignmentSource.DEFAULT, result.source)
        assertEquals(DetourRemoteConfigRefreshResult(false, null), refresh)
        assertEquals(emptyList<FakeBackend.Recorded>(), h.backend.requests)
        assertEquals(emptyList<String>(), h.storage.writes)
        assertTrue(h.foreground.isEmpty())
    }

    @Test
    fun `enabling later starts the launch`() = runTest {
        val h = harness(
            config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", enabled = false),
            backend = backendWith("""{"promo":${ruleJson("B")}}"""),
        )
        advanceUntilIdle()

        h.runtime.setEnabled(true)
        assertFalse(h.runtime.experiment(promo).isResolved)
        advanceUntilIdle()

        assertEquals("B", h.runtime.experiment(promo).variant)
        assertEquals(1, h.backend.posted("/exposures").size)
    }

    @Test
    fun `disabling ignores the session and sends nothing more`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))
        advanceUntilIdle()

        h.runtime.setEnabled(false)
        val result = h.runtime.experiment(promo)
        result.logOutcome("purchase")
        advanceUntilIdle()

        assertEquals("A", result.variant)
        assertTrue(result.isResolved)
        assertEquals(0, h.backend.count("/exposures"))
        assertEquals(0, h.backend.count("/api/analytics/event"))
        assertTrue(h.foreground.isEmpty())
    }

    @Test
    fun `enabling again after a disable keeps the session and sends each exposure once`() = runTest {
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""))
        advanceUntilIdle()
        assertEquals("B", h.runtime.experiment(promo).variant)
        advanceUntilIdle()

        h.runtime.setEnabled(false)
        advanceUntilIdle()
        assertEquals("A", h.runtime.experiment(promo).variant)

        h.runtime.setEnabled(true)
        advanceUntilIdle()
        val result = h.runtime.experiment(promo)
        result.logOutcome("purchase")
        advanceUntilIdle()

        assertTrue(result.isResolved)
        assertEquals("B", result.variant)
        assertEquals(1, h.backend.count("/remote-config"))
        assertEquals(1, h.backend.posted("/exposures").size)
        assertEquals(1, h.backend.posted("/api/analytics/event").size)
        assertEquals(1, h.foreground.size)
    }

    @Test
    fun `a config fetched while consent is withdrawn is not stored, and enabling again fetches it`() = runTest {
        val backend = backendWith("""{"promo":${ruleJson("B")}}""")
        val h = harness(backend = backend)
        backend.onRemoteConfigRequest = {
            backend.onRemoteConfigRequest = null
            h.runtime.setEnabled(false)
        }
        advanceUntilIdle()

        assertEquals(1, backend.count("/remote-config"))
        assertFalse(h.storage.store.containsKey(configKey))
        assertFalse(configKey in h.storage.writes)

        h.runtime.setEnabled(true)
        advanceUntilIdle()

        assertEquals(2, backend.count("/remote-config"))
        assertEquals("B", h.runtime.experiment(promo).variant)
        assertTrue(h.storage.store.containsKey(configKey))
    }

    @Test
    fun `setEnabled false before start wins over the config`() = runTest {
        val backend = backendWith("""{"promo":${ruleJson("B")}}""")
        val storage = InMemoryStorage()
        val config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", enabled = true, registry = listOf(promo))

        DetourExperiments.setEnabled(false)
        DetourExperiments.start(config) { environment(backend, storage) }
        advanceUntilIdle()

        val result = DetourExperiments.experiment(promo)
        assertTrue(DetourExperiments.isReady.value)
        assertTrue(result.isResolved)
        assertEquals("A", result.variant)
        assertEquals(emptyList<FakeBackend.Recorded>(), backend.requests)
        assertEquals(emptyList<String>(), storage.writes)

        DetourExperiments.setEnabled(true)
        advanceUntilIdle()

        assertEquals("B", DetourExperiments.experiment(promo).variant)
    }

    @Test
    fun `setEnabled true before start wins over the config`() = runTest {
        val backend = backendWith("""{"promo":${ruleJson("B")}}""")
        val config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", enabled = false, registry = listOf(promo))

        DetourExperiments.setEnabled(true)
        DetourExperiments.start(config) { environment(backend, InMemoryStorage()) }
        advanceUntilIdle()

        assertEquals("B", DetourExperiments.experiment(promo).variant)
    }

    @Test
    fun `a fetch that throws something other than an IOException still starts the session`() = runTest {
        val backend = FakeBackend().apply { remoteConfigFailure = IllegalStateException("broken interceptor") }
        val h = harness(backend = backend)

        advanceUntilIdle()

        val result = h.runtime.experiment(promo)
        assertTrue(result.isResolved)
        assertEquals("A", result.variant)
        assertEquals(DetourRemoteConfigRefreshResult(false, null), h.runtime.refreshRemoteConfig())
    }

    @Test
    fun `a 404 drops the cached config for the next launch, and this launch keeps its session`() = runTest {
        val storage = InMemoryStorage(mapOf(configKey to remoteConfigJson(2, """{"promo":${ruleJson("B")}}""")))
        val h = harness(storage = storage, backend = FakeBackend().apply { remoteConfig = FakeBackend.Reply(404) })

        advanceUntilIdle()

        assertEquals("B", h.runtime.experiment(promo).variant)
        assertFalse(storage.store.containsKey(configKey))
    }

    @Test
    fun `a cached config starts the session without waiting for the fetch`() = runTest {
        val storage = InMemoryStorage(mapOf(configKey to remoteConfigJson(2, """{"promo":${ruleJson("A")}}""")))
        val backend = FakeBackend()
        backend.remoteConfig = FakeBackend.Reply(200, remoteConfigJson(3, """{"promo":${ruleJson("B")}}"""))
        val h = harness(storage = storage, backend = backend)

        advanceUntilIdle()

        // The fetched version 3 is cached for the next cold start; this launch stays on version 2.
        assertEquals("A", h.runtime.experiment(promo).variant)
        assertEquals(3.0, DetourRemoteConfig.parse(Json.parse(storage.store[configKey]))!!.version, 0.0)
    }

    @Test
    fun `the remote config is fetched at launch and on a foreground, with no polling`() = runTest {
        val h = harness(backend = backendWith())
        advanceUntilIdle()
        assertEquals(1, h.backend.count("/remote-config"))

        advanceTimeBy(6 * 60 * 60 * 1000L)
        advanceUntilIdle()
        assertEquals(1, h.backend.count("/remote-config"))

        h.foreground.single().invoke()
        advanceUntilIdle()
        assertEquals(2, h.backend.count("/remote-config"))
    }

    @Test
    fun `clearData drops the queued events in memory and storage and the cached config, and keeps the device id`() = runTest {
        val storage = InMemoryStorage(mapOf("Detour_deviceId" to TEST_DEVICE_ID))
        val backend = backendWith("""{"promo":${ruleJson("B")}}""").apply { events = FakeBackend.Reply(503) }
        val h = harness(storage = storage, backend = backend)
        advanceUntilIdle()
        h.runtime.experiment(promo).logOutcome("purchase")
        runCurrent()
        assertEquals(2, h.runtime.pendingCount)
        assertTrue(storage.store.containsKey(EventSink.OUTBOX_STORAGE_KEY))
        assertTrue(storage.store.containsKey(configKey))

        h.runtime.setEnabled(false)
        h.runtime.clearData()
        advanceUntilIdle()

        assertEquals(0, h.runtime.pendingCount)
        assertFalse(storage.store.containsKey(EventSink.OUTBOX_STORAGE_KEY))
        assertFalse(storage.store.containsKey(EventSink.OUTCOME_OUTBOX_STORAGE_KEY))
        assertFalse(storage.store.containsKey(configKey))
        assertEquals(TEST_DEVICE_ID, storage.store["Detour_deviceId"])
    }

    @Test
    fun `clearData before any enable removes the stored data too`() = runTest {
        val storage = InMemoryStorage(
            mapOf(
                EventSink.OUTBOX_STORAGE_KEY to "[]",
                EventSink.OUTCOME_OUTBOX_STORAGE_KEY to "[]",
                configKey to remoteConfigJson(1),
            ),
        )
        val h = harness(storage = storage, config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", enabled = false))

        h.runtime.clearData()

        assertTrue(storage.store.isEmpty())
        assertTrue(h.backend.requests.isEmpty())
    }

    @Test
    fun `clearData waits for a fetch in flight, which then stores nothing`() = runTest {
        val gate = CountDownLatch(1)
        val backend = backendWith("""{"promo":${ruleJson("B")}}""").apply { remoteConfigGate = gate }
        val storage = InMemoryStorage()
        val h = harness(storage = storage, backend = backend, io = Dispatchers.IO)
        runCurrent()
        // The launch's fetch is out, and waits for the gate.
        while (backend.count("/remote-config") == 0) Thread.sleep(5)

        val clearing = async { h.runtime.clearData() }
        runCurrent()
        assertFalse(clearing.isCompleted)

        gate.countDown()
        clearing.await()

        assertFalse(storage.store.containsKey(configKey))
    }

    @Test
    fun `a stored config still being read when clearData runs is not used afterwards`() = runTest {
        val stored = InMemoryStorage(mapOf(configKey to remoteConfigJson(2, """{"promo":${ruleJson("B")}}""")))
        val slow = SlowReadStorage(stored, gatedKey = configKey)
        val backend = FakeBackend().apply { remoteConfig = FakeBackend.Reply(500) }
        val h = harness(storage = stored, readsThrough = slow, backend = backend)
        runCurrent()

        h.runtime.clearData()
        slow.gate.complete(Unit)
        advanceUntilIdle()

        val result = h.runtime.experiment(promo)
        assertTrue(result.isResolved)
        assertEquals("A", result.variant)
        assertEquals(DetourAssignmentSource.DEFAULT, result.source)
        assertFalse(stored.store.containsKey(configKey))
    }

    @Test
    fun `a failed fetch in flight does not fail the clear`() = runTest {
        val gate = CountDownLatch(1)
        val backend = FakeBackend().apply {
            remoteConfig = FakeBackend.Reply(500)
            remoteConfigGate = gate
        }
        val storage = InMemoryStorage(mapOf(configKey to remoteConfigJson(1)))
        val h = harness(storage = storage, backend = backend, io = Dispatchers.IO)
        runCurrent()
        while (backend.count("/remote-config") == 0) Thread.sleep(5)

        val clearing = async { h.runtime.clearData() }
        gate.countDown()
        clearing.await()

        assertFalse(storage.store.containsKey(configKey))
    }

    @Test
    fun `a device id that cannot be read leaves every rule on its default`() = runTest {
        val h = harness(
            backend = backendWith("""{"promo":${ruleJson("B")}}""", """{"dark_mode":${ruleJson("B")}}"""),
            deviceId = { throw IllegalStateException("broken storage") },
            config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1"),
        )
        advanceUntilIdle()

        val result = h.runtime.experiment(promo)
        assertTrue(result.isResolved)
        assertEquals("A", result.variant)
        assertEquals(DetourAssignmentSource.DEFAULT, result.source)
    }

    @Test
    fun `events carry the device id of the session, even if the Detour SDK gives another one later`() = runTest {
        var id = "11111111-1111-4111-8111-111111111111"
        val h = harness(backend = backendWith("""{"promo":${ruleJson("B")}}"""), deviceId = { id })
        advanceUntilIdle()
        val bucketedOn = id
        id = "22222222-2222-4222-8222-222222222222"

        h.runtime.experiment(promo).logOutcome("purchase")
        advanceUntilIdle()

        assertEquals(bucketedOn, h.backend.posted("/exposures").single().get("deviceId").asString)
        assertEquals(bucketedOn, h.backend.posted("/api/analytics/event").single().get("device_id").asString)
    }

    @Test
    fun `a forced link and overrides work in a debuggable build only`() = runTest {
        val config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", overrides = mapOf("dark_mode" to "B"))
        val release = harness(config = config)
        advanceUntilIdle()
        assertFalse(release.runtime.handleUrl("myapp://x?detour_experiments_force=promo:B"))
        assertEquals("A", release.runtime.experiment(promo).variant)
        assertFalse(release.runtime.flag(darkMode).isEnabled)

        val debug = harness(config = config, debuggable = true)
        advanceUntilIdle()
        assertTrue(debug.runtime.handleUrl("myapp://x?detour_experiments_force=promo:B"))
        val forced = debug.runtime.experiment(promo)
        val overridden = debug.runtime.flag(darkMode)
        advanceUntilIdle()

        assertEquals("B", forced.variant)
        assertEquals(DetourAssignmentSource.DEV_OVERRIDE, forced.source)
        assertTrue(overridden.isEnabled)
        val exposures = debug.backend.posted("/exposures")
        assertEquals(listOf("promo", "dark_mode"), exposures.map { it.get("experimentKey").asString })
        assertTrue(exposures.all { it.get("isDev").asBoolean && it.get("configVersion") == null })
    }

    @Test
    fun `devEvents false drops the events of a debuggable build`() = runTest {
        val h = harness(
            config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", devEvents = false),
            backend = backendWith("""{"promo":${ruleJson("B")}}"""),
            debuggable = true,
        )
        advanceUntilIdle()

        h.runtime.experiment(promo).logOutcome("purchase")
        advanceUntilIdle()

        assertEquals(0, h.backend.count("/exposures"))
        assertEquals(0, h.backend.count("/api/analytics/event"))
    }

    @Test
    fun `onLogEvent receives the events instead of Detour`() = runTest {
        val received = mutableListOf<DetourExperimentEvent>()
        val h = harness(
            config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", onLogEvent = { received += it }),
            backend = backendWith("""{"promo":${ruleJson("B")}}"""),
        )
        advanceUntilIdle()

        h.runtime.experiment(promo).logOutcome("purchase", value = 1.0)
        advanceUntilIdle()

        assertEquals(listOf(DetourExposureEvent::class, DetourOutcomeEvent::class), received.map { it::class })
        val exposure = received[0] as DetourExposureEvent
        assertEquals("B", exposure.variant)
        assertEquals(2.0, exposure.configVersion!!, 0.0)
        assertEquals(0, h.backend.count("/exposures"))
        assertEquals(emptyList<String>(), h.storage.writes.filter { it.contains("outbox") })
    }

    @Test
    fun `the payload of the remote config wins over the declared one`() = runTest {
        val declared = DetourExperiment(
            key = "promo",
            payloads = mapOf("A" to mapOf("title" to "Old"), "B" to mapOf("title" to "Declared")),
        )
        val h = harness(
            backend = backendWith("""{"promo":${ruleJson("B", extra = ""","payloads":{"B":{"title":"Remote","n":2}}""")}}"""),
        )

        assertEquals(mapOf("title" to "Old"), h.runtime.experiment(declared).payload)
        advanceUntilIdle()

        assertEquals(mapOf("title" to "Remote", "n" to 2.0), h.runtime.experiment(declared).payload)
    }

    @Test
    fun `a failing send retries with backoff and keeps the events stored`() = runTest {
        val backend = backendWith("""{"promo":${ruleJson("B")}}""").apply {
            events = FakeBackend.Reply(429, headers = mapOf("Retry-After" to "60"))
        }
        val h = harness(backend = backend)
        advanceUntilIdle()
        h.runtime.experiment(promo)
        runCurrent()
        assertEquals(1, backend.count("/exposures"))
        assertEquals(1, h.runtime.pendingCount)

        advanceTimeBy(59_000)
        runCurrent()
        assertEquals(1, backend.count("/exposures"))

        backend.events = FakeBackend.Reply(200)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, backend.count("/exposures"))
        assertEquals(0, h.runtime.pendingCount)
    }
}
