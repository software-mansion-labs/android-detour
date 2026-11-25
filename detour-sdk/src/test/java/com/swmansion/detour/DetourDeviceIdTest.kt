package com.swmansion.detour

import android.content.Context
import android.os.Looper
import com.swmansion.detour.analytics.DetourAnalytics
import com.swmansion.detour.analytics.DeviceIds
import com.swmansion.detour.storage.StorageKeys
import com.swmansion.detour.test.InMemoryStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
class DetourDeviceIdTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        DeviceIds.resetForTests()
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
