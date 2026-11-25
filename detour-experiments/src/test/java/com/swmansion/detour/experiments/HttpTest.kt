package com.swmansion.detour.experiments

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient()
    private val headers = ExperimentsHttp.headers("key-1", "app-1")

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private suspend fun post(vararg events: String) = ExperimentsHttp.postEvents(
        client, Dispatchers.IO, server.url("/api/experiments/exposures").toString(), headers,
        events.map { Fixtures.json(it) }, now = { 0L },
    )

    @Test
    fun `sends the SDK headers, with the version of the Detour SDK`() {
        assertEquals(
            mapOf(
                "Authorization" to "Bearer key-1",
                "X-App-ID" to "app-1",
                "X-SDK" to "detour-experiments-android/${com.swmansion.detour.BuildConfig.SDK_VERSION}",
            ),
            headers,
        )
        assertEquals(mapOf("X-SDK" to BuildConfig.SDK_HEADER_VALUE), ExperimentsHttp.headers("", " "))
    }

    @Test
    fun `posts the events as one JSON batch`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200))

        val result = post("""{"id":"1"}""", """{"id":"2"}""")

        val request = server.takeRequest()
        assertEquals(TransportResult.Sent(), result)
        assertEquals("POST", request.method)
        assertEquals("""{"events":[{"id":"1"},{"id":"2"}]}""", request.body.readUtf8())
        assertTrue(request.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals("Bearer key-1", request.getHeader("Authorization"))
        assertEquals("app-1", request.getHeader("X-App-ID"))
        assertEquals(BuildConfig.SDK_HEADER_VALUE, request.getHeader("X-SDK"))
    }

    @Test
    fun `reads the refused events of a 2xx answer`() = runTest {
        server.enqueue(MockResponse().setBody("""{"rejected":[{"index":1,"error":"bad"},{"index":"x"}]}"""))

        assertEquals(TransportResult.Sent(listOf(Rejection(1, "bad"))), post("{}", "{}"))
    }

    @Test
    fun `a 2xx with a malformed body still means the batch arrived`() = runTest {
        server.enqueue(MockResponse().setBody("not json"))

        assertEquals(TransportResult.Sent(), post("{}"))
    }

    @Test
    fun `retries a 5xx, a 408 and a 429, honouring Retry-After, but not another 4xx`() = runTest {
        for ((status, retryable) in listOf(500 to true, 503 to true, 408 to true, 429 to true, 400 to false, 404 to false, 413 to false)) {
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "30"))
            val result = post("{}") as TransportResult.Failed
            assertEquals("status $status", retryable, result.retryable)
            assertEquals(30_000L, result.retryAfterMs)
        }
    }

    @Test
    fun `a network error is retryable`() = runTest {
        server.shutdown()

        val result = post("{}") as TransportResult.Failed

        assertTrue(result.retryable)
        assertNull(result.retryAfterMs)
    }

    // The remote config fetch, against a real HTTP server.

    private fun kotlinx.coroutines.test.TestScope.fetcher(cache: RemoteConfigCache) = RemoteConfigFetcher(
        backgroundScope, Dispatchers.IO, client, server.url("/api/experiments/remote-config").toString(),
        headers, cache, ExperimentsLog.SILENT,
    )

    @Test
    fun `fetches the remote config with the SDK headers and caches a newer version only`() = runTest {
        val storage = InMemoryStorage()
        val cache = RemoteConfigCache(storage, "app-1")
        val fetcher = fetcher(cache)
        server.enqueue(MockResponse().setBody(remoteConfigJson(2)))
        server.enqueue(MockResponse().setBody(remoteConfigJson(1)))
        server.enqueue(MockResponse().setBody(remoteConfigJson(3)))

        assertTrue(fetcher.refresh().changed)
        assertFalse(fetcher.refresh().changed)
        assertTrue(fetcher.refresh().changed)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("Bearer key-1", request.getHeader("Authorization"))
        assertEquals("app-1", request.getHeader("X-App-ID"))
        assertEquals(3.0, cache.read()!!.version, 0.0)
        assertEquals(3.0, DetourRemoteConfig.parse(Json.parse(storage.store["detour-experiments:remote_config:app-1"]))!!.version, 0.0)
        assertTrue(cache.fetchSettled)
    }

    @Test
    fun `concurrent refreshes share one request`() = runTest {
        val cache = RemoteConfigCache(InMemoryStorage(), "app-1")
        val fetcher = fetcher(cache)
        server.enqueue(MockResponse().setBody(remoteConfigJson(2)).setBodyDelay(200, java.util.concurrent.TimeUnit.MILLISECONDS))

        val first = async { fetcher.refresh() }
        val second = async { fetcher.refresh() }

        assertEquals(first.await(), second.await())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a 401, 403 or 404 drops the cached config`() = runTest {
        for (status in listOf(401, 403, 404)) {
            val storage = InMemoryStorage()
            val cache = RemoteConfigCache(storage, "app-1")
            cache.apply(Fixtures.config(remoteConfigJson(2)))
            server.enqueue(MockResponse().setResponseCode(status))

            val result = fetcher(cache).refresh()

            assertTrue("status $status", result.changed)
            assertNull(result.config)
            assertNull(cache.read())
            assertFalse(storage.store.containsKey("detour-experiments:remote_config:app-1"))
        }
    }

    @Test
    fun `a 500, a malformed body or a network error keeps the cached config`() = runTest {
        val cache = RemoteConfigCache(InMemoryStorage(), "app-1")
        cache.apply(Fixtures.config(remoteConfigJson(2)))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setBody("""{"version":"3"}"""))

        assertFalse(fetcher(cache).refresh().changed)
        assertFalse(fetcher(cache).refresh().changed)
        server.shutdown()
        assertFalse(fetcher(cache).refresh().changed)

        assertEquals(2.0, cache.read()!!.version, 0.0)
    }
}
