package com.swmansion.detour.experiments

import com.swmansion.detour.storage.DetourStorage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** In-memory storage for unit tests. A copy of the Detour SDK's test helper, plus a write log. */
internal class InMemoryStorage(initial: Map<String, String> = emptyMap()) : DetourStorage {

    val store = ConcurrentHashMap(initial)
    val writes = CopyOnWriteArrayList<String>()
    var failWrites = false

    override suspend fun getItem(key: String): String? = store[key]

    override suspend fun setItem(key: String, value: String) {
        if (failWrites) throw IllegalStateException("disk full")
        writes.add(key)
        store[key] = value
    }

    override suspend fun removeItem(key: String) {
        store.remove(key)
    }
}

/** Answers every request in the calling thread, with no network. Records what it got. */
internal class FakeBackend : okhttp3.Interceptor {

    data class Reply(val code: Int, val body: String = "{}", val headers: Map<String, String> = emptyMap())

    data class Recorded(val method: String, val path: String, val headers: okhttp3.Headers, val body: String?)

    val requests = CopyOnWriteArrayList<Recorded>()

    @Volatile
    var remoteConfig: Reply = Reply(404)

    @Volatile
    var events: Reply = Reply(200)

    // Holds the remote config answer until it opens. Use with a real IO dispatcher only.
    @Volatile
    var remoteConfigGate: java.util.concurrent.CountDownLatch? = null

    @Volatile
    var remoteConfigFailure: RuntimeException? = null

    // Runs while a remote config request is out, before it is answered.
    @Volatile
    var onRemoteConfigRequest: (() -> Unit)? = null

    val client: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder().addInterceptor(this).build()

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val request = chain.request()
        val body = request.body?.let { okio.Buffer().also(it::writeTo).readUtf8() }
        val path = request.url.encodedPath
        requests += Recorded(request.method, path, request.headers, body)
        val reply = if (path.endsWith("/remote-config")) {
            onRemoteConfigRequest?.invoke()
            remoteConfigGate?.await(5, java.util.concurrent.TimeUnit.SECONDS)
            remoteConfigFailure?.let { throw it }
            remoteConfig
        } else {
            events
        }
        return okhttp3.Response.Builder()
            .request(request)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(reply.code)
            .message("")
            .apply { reply.headers.forEach { (name, value) -> header(name, value) } }
            .body(okhttp3.ResponseBody.Companion.run { reply.body.toResponseBody(null) })
            .build()
    }

    fun count(pathSuffix: String) = requests.count { it.path.endsWith(pathSuffix) }

    fun posted(pathSuffix: String): List<com.google.gson.JsonObject> =
        requests.filter { it.path.endsWith(pathSuffix) }.flatMap { request ->
            (com.google.gson.JsonParser.parseString(request.body).asJsonObject.getAsJsonArray("events"))
                .map { it.asJsonObject }
        }
}

internal const val TEST_DEVICE_ID = "00000000-0000-4000-8000-000000000000"

internal fun remoteConfigJson(version: Int, experiments: String = "{}", flags: String = "{}") =
    """{"version":$version,"updatedAt":"2026-11-10T00:00:00.000Z","experiments":$experiments,"flags":$flags}"""

// Every enrolled device lands on `variant`.
internal fun ruleJson(variant: String = "B", rollout: Int = 100, extra: String = "") =
    """{"status":"running","enabled":true,"rolloutPercent":$rollout,"variants":["A","B"],""" +
        """"variantWeights":{"A":${if (variant == "A") 1 else 0},"B":${if (variant == "B") 1 else 0}},"winner":null$extra}"""
