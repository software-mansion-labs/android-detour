package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// Hardcoded, with no override, so that no config can point an app build at another backend.
internal const val BASE_URL = "https://godetour.dev"

internal class ExperimentsEndpoints(baseUrl: String) {
    val remoteConfig = "$baseUrl/api/experiments/remote-config"
    val exposures = "$baseUrl/api/experiments/exposures"

    // Outcomes are App Events, not a Detour Experiments event type.
    val appEvents = "$baseUrl/api/analytics/event"
}

internal object ExperimentsHttp {

    const val REQUEST_TIMEOUT_MS = 8_000L

    // Its own client: the Detour SDK's is internal to that module.
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun headers(apiKey: String, appId: String): Map<String, String> = buildMap {
        if (apiKey.isNotBlank()) put("Authorization", "Bearer $apiKey")
        if (appId.isNotBlank()) put("X-App-ID", appId)
        put("X-SDK", BuildConfig.SDK_HEADER_VALUE)
    }

    // A 4xx other than 408 and 429 means the payload itself is wrong, so resending cannot help.
    fun statusIsRetryable(status: Int): Boolean {
        if (status == 408 || status == 429) return true
        return status < 400 || status >= 500
    }

    suspend fun postEvents(
        client: OkHttpClient,
        io: CoroutineDispatcher,
        url: String,
        headers: Map<String, String>,
        events: List<JsonObject>,
        now: () -> Long,
    ): TransportResult = withContext(io) {
        val body = JsonObject().apply { add("events", JsonArray().apply { events.forEach { add(it) } }) }
        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON))
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    return@withContext TransportResult.Sent(readRejections(response.body?.string()))
                }
                TransportResult.Failed(
                    retryable = statusIsRetryable(response.code),
                    error = IOException("Failed with status ${response.code}"),
                    retryAfterMs = RetryAfter.parse(response.header("Retry-After"), now()),
                )
            }
        } catch (e: IOException) {
            TransportResult.Failed(retryable = true, error = e)
        }
    }

    // A 2xx whose body is missing or malformed still means the batch arrived.
    private fun readRejections(body: String?): List<Rejection> {
        val rejected = (Json.parse(body) as? JsonObject)?.get("rejected") as? JsonArray ?: return emptyList()
        return rejected.mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            val index = Json.double(entry.get("index")) ?: return@mapNotNull null
            val error = Json.string(entry.get("error")) ?: return@mapNotNull null
            Rejection(index.toInt(), error)
        }
    }
}
