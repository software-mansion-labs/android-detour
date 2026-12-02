package com.swmansion.detour

import android.content.Context
import android.os.Looper
import android.util.Log
import com.swmansion.detour.analytics.DetourAnalytics
import com.swmansion.detour.analytics.DeviceIds
import com.swmansion.detour.storage.DefaultStorageProvider
import com.swmansion.detour.storage.StorageKeys
import com.swmansion.detour.test.InMemoryStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class DetourDeviceIdTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        DeviceIds.resetForTests()
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        DeviceIds.resetForTests()
    }

    @Test
    fun `getDeviceId stores the id it generates`() = runTest {
        val storage = InMemoryStorage()

        val id = Detour.getDeviceId(context, storage)

        assertEquals(id, storage.getItem(StorageKeys.DEVICE_ID))
    }

    @Test
    fun `getDeviceId returns the id already stored`() = runTest {
        val storage = InMemoryStorage()
        storage.setItem(StorageKeys.DEVICE_ID, "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")

        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", Detour.getDeviceId(context, storage))
    }

    @Test
    fun `analytics and getDeviceId share one id in memory`() = runTest {
        val analyticsStorage = InMemoryStorage()
        DetourAnalytics.initialize(DetourConfig(apiKey = "key", appId = "app"), analyticsStorage)
        val analyticsId = DeviceIds.provider(analyticsStorage).getDeviceId()

        // A second storage object, as an app that builds its storage twice would pass.
        val id = Detour.getDeviceId(context, InMemoryStorage())

        assertEquals(analyticsId, id)
    }

    @Test
    fun `the storage of initialize wins over an earlier getDeviceId with another storage`() = runTest {
        val earlier = InMemoryStorage()
        val configured = InMemoryStorage()
        configured.setItem(StorageKeys.DEVICE_ID, "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val earlierId = Detour.getDeviceId(context, earlier)

        DetourAnalytics.initialize(DetourConfig(apiKey = "key", appId = "app", storage = configured), configured)

        assertNotEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", earlierId)
        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", Detour.getDeviceId(context, earlier))
        assertEquals("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", Detour.getDeviceId(context, configured))
        assertEquals(1, storageWarnings().size)
    }

    @Test
    fun `initialize keeps the provider of an earlier getDeviceId with the same storage`() = runTest {
        val storage = InMemoryStorage()
        val earlier = DeviceIds.provider(storage)
        val earlierId = Detour.getDeviceId(context, storage)

        DetourAnalytics.initialize(DetourConfig(apiKey = "key", appId = "app", storage = storage), storage)

        assertSame(earlier, DeviceIds.provider(storage))
        assertEquals(earlierId, Detour.getDeviceId(context, storage))
        assertTrue(storageWarnings().isEmpty())
    }

    @Test
    fun `initialize keeps the provider of an earlier getDeviceId when both use the default storage`() = runTest {
        val earlier = DeviceIds.provider(DefaultStorageProvider(context))

        DetourAnalytics.initialize(DetourConfig(apiKey = "key", appId = "app"), DefaultStorageProvider(context))

        assertSame(earlier, DeviceIds.provider(DefaultStorageProvider(context)))
        assertTrue(storageWarnings().isEmpty())
    }

    @Test
    fun `initialize without an earlier getDeviceId logs no warning`() = runTest {
        val storage = InMemoryStorage()

        DetourAnalytics.initialize(DetourConfig(apiKey = "key", appId = "app", storage = storage), storage)

        assertEquals(Detour.getDeviceId(context), storage.getItem(StorageKeys.DEVICE_ID))
        assertTrue(storageWarnings().isEmpty())
    }

    private fun storageWarnings() =
        ShadowLog.getLogsForTag("Detour").filter { it.type == Log.WARN && "[Detour:DEVICE_ID]" in it.msg }

    @Test
    fun `concurrent first calls get one id`() = runTest {
        val storage = InMemoryStorage()

        val ids = (1..20).map { async { Detour.getDeviceId(context, storage) } }.awaitAll()

        assertEquals(1, ids.toSet().size)
        assertEquals(ids.first(), storage.getItem(StorageKeys.DEVICE_ID))
    }

    @Test
    fun `the Java overload calls back on the main thread`() {
        val storage = InMemoryStorage()
        val expected = runBlocking { Detour.getDeviceId(context, storage) }
        val received = AtomicReference<String?>(null)
        val thread = AtomicReference<Thread?>(null)

        Detour.getDeviceId(context, storage) { id ->
            received.set(id)
            thread.set(Thread.currentThread())
        }
        val deadline = System.currentTimeMillis() + 5_000
        while (received.get() == null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        assertEquals(expected, received.get())
        assertEquals(Looper.getMainLooper().thread, thread.get())
    }

    @Test
    fun `the Java overload does not call back when the storage fails`() {
        val failing = object : com.swmansion.detour.storage.DetourStorage {
            override suspend fun getItem(key: String): String? = throw IllegalStateException("broken")
            override suspend fun setItem(key: String, value: String) = Unit
        }
        val received = AtomicReference<String?>(null)

        Detour.getDeviceId(context, failing) { id -> received.set(id) }
        Thread.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(received.get())
    }
}
