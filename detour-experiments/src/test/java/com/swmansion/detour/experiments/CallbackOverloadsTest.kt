package com.swmansion.detour.experiments

import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// The callback overloads of the suspend functions, for Java callers. Real threads: the callbacks
// are posted to the main looper from another thread.
@RunWith(RobolectricTestRunner::class)
class CallbackOverloadsTest {

    private val promo = DetourExperiment(key = "promo", metrics = listOf("purchase"))
    private val configKey = "detour-experiments:remote_config:app-1"
    private val executor = Executors.newSingleThreadExecutor()
    private val storage = InMemoryStorage()
    private val backend = FakeBackend().apply {
        remoteConfig = FakeBackend.Reply(200, remoteConfigJson(2, """{"promo":${ruleJson("B")}}"""))
    }

    @After
    fun tearDown() {
        DetourExperiments.resetForTests()
        executor.shutdownNow()
    }

    private fun start() {
        val config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", registry = listOf(promo))
        DetourExperiments.start(config) {
            ExperimentsEnvironment(
                dispatcher = executor.asCoroutineDispatcher(),
                io = Dispatchers.IO,
                http = backend.client,
                baseUrl = BASE_URL,
                storage = storage,
                deviceId = { TEST_DEVICE_ID },
                attributes = { DeviceAttributes(platform = "android") },
                debuggable = false,
                now = System::currentTimeMillis,
                subscribeForeground = { { } },
            )
        }
    }

    private fun awaitOnMain(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("the callback did not run", done())
    }

    private fun awaitReady() {
        val ready = AtomicBoolean(false)
        DetourExperiments.waitUntilReady { ready.set(true) }
        awaitOnMain { ready.get() }
    }

    @Test
    fun `waitUntilReady calls back on the main thread once the session started`() {
        start()
        val thread = AtomicReference<Thread?>(null)

        DetourExperiments.waitUntilReady { thread.set(Thread.currentThread()) }
        awaitOnMain { thread.get() != null }

        assertEquals(Looper.getMainLooper().thread, thread.get())
        assertTrue(DetourExperiments.isReady.value)
        assertEquals("B", DetourExperiments.experiment(promo).variant)
    }

    @Test
    fun `refreshRemoteConfig calls back with the result`() {
        start()
        awaitReady()
        backend.remoteConfig = FakeBackend.Reply(200, remoteConfigJson(3))
        val result = AtomicReference<DetourRemoteConfigRefreshResult?>(null)

        DetourExperiments.refreshRemoteConfig { result.set(it) }
        awaitOnMain { result.get() != null }

        assertTrue(result.get()!!.changed)
        assertEquals(remoteConfigJson(3), storage.store[configKey])
    }

    @Test
    fun `flush and clearData call back once their work is done`() {
        backend.events = FakeBackend.Reply(503)
        start()
        awaitReady()
        DetourExperiments.experiment(promo).logOutcome("purchase")

        val flushed = AtomicBoolean(false)
        DetourExperiments.flush { flushed.set(true) }
        awaitOnMain { flushed.get() }
        assertEquals(2, DetourExperiments.pendingCount)

        DetourExperiments.setEnabled(false)
        val cleared = AtomicBoolean(false)
        DetourExperiments.clearData { cleared.set(true) }
        awaitOnMain { cleared.get() }

        assertEquals(0, DetourExperiments.pendingCount)
        assertFalse(storage.store.containsKey(EventSink.OUTBOX_STORAGE_KEY))
        assertFalse(storage.store.containsKey(EventSink.OUTCOME_OUTBOX_STORAGE_KEY))
        assertFalse(storage.store.containsKey(configKey))
    }
}
