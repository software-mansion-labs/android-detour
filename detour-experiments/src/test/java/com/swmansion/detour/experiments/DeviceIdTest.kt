package com.swmansion.detour.experiments

import android.content.Context
import com.swmansion.detour.Detour
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

// Against the real `Detour.getDeviceId`. Its id is process-wide, so this class holds one test only.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DeviceIdTest {

    @Test
    fun `exposures carry the Detour SDK's device id, which experiments never writes or clears`() = runTest {
        val context: Context = RuntimeEnvironment.getApplication()
        val coreId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val storage = InMemoryStorage(mapOf("Detour_deviceId" to coreId))
        val backend = FakeBackend().apply {
            remoteConfig = FakeBackend.Reply(200, remoteConfigJson(2, """{"promo":${ruleJson("B")}}"""))
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val config = DetourExperimentsConfig(apiKey = "key-1", appId = "app-1", storage = storage)
        val runtime = ExperimentsRuntime(
            config,
            ExperimentsEnvironment(
                dispatcher = dispatcher,
                io = dispatcher,
                http = backend.client,
                baseUrl = BASE_URL,
                storage = storage,
                deviceId = { Detour.getDeviceId(context, config.storage) },
                attributes = { DeviceAttributes(platform = "android") },
                debuggable = false,
                now = { testScheduler.currentTime },
                subscribeForeground = { { } },
            ),
        )

        runtime.start()
        advanceUntilIdle()
        val result = runtime.experiment(DetourExperiment("promo"))
        advanceUntilIdle()
        runtime.setEnabled(false)
        runtime.clearData()

        assertEquals("B", result.variant)
        assertEquals(coreId, backend.posted("/exposures").single().get("deviceId").asString)
        assertEquals(coreId, Detour.getDeviceId(context, storage))
        assertFalse("Detour_deviceId" in storage.writes)
        assertEquals(coreId, storage.store["Detour_deviceId"])
    }
}
