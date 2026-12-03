package com.swmansion.detour.experiments

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** The result of `DetourExperiments.refreshRemoteConfig()`. */
data class DetourRemoteConfigRefreshResult(
    /** Whether the cached config changed. It takes effect from the next cold start. */
    val changed: Boolean,
    /** The config the request returned, if it returned one that could be read. */
    val config: DetourRemoteConfig?,
)

// One request at a time: a refresh while one is in flight joins it. Every method must run on
// [scope]'s dispatcher.
internal class RemoteConfigFetcher(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val client: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String>,
    private val cache: RemoteConfigCache,
    private val log: ExperimentsLog,
    // Consent, read when a request returns: it may have been withdrawn while the request was out.
    private val mayStore: () -> Boolean,
) {
    private class Outcome(val config: DetourRemoteConfig?, val accessLost: Boolean)

    private var inFlight: Deferred<DetourRemoteConfigRefreshResult>? = null

    // A refresh runs on every foreground, so an unreachable dashboard warns once per failure streak.
    @Volatile
    private var failureStreak = false

    suspend fun refresh(): DetourRemoteConfigRefreshResult {
        val request = inFlight ?: scope.async(start = CoroutineStart.LAZY) {
            try {
                refreshOnce()
            } finally {
                inFlight = null
            }
        }.also {
            inFlight = it
            it.start()
        }
        return request.await()
    }

    // For `clearData`: a refresh in flight would write the cache again after the clear.
    suspend fun whenSettled() {
        inFlight?.join()
    }

    private suspend fun refreshOnce(): DetourRemoteConfigRefreshResult {
        val outcome = request()
        // The answer is dropped, and the fetch is not settled: the next launch fetches again.
        if (!mayStore()) return DetourRemoteConfigRefreshResult(changed = false, config = null)
        // The session of this launch keeps its assignments; the next cold start gets the defaults.
        val changed = if (outcome.accessLost) cache.clear() else cache.apply(outcome.config)
        cache.markFetchSettled()
        return DetourRemoteConfigRefreshResult(changed, outcome.config)
    }

    private suspend fun request(): Outcome = try {
        withContext(io) {
            val request = Request.Builder()
                .url(url)
                .get()
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code in ACCESS_LOST_STATUSES) {
                    log.warn(
                        "Remote config answered ${response.code}: check the API key and App ID, and that " +
                            "Experiments is enabled for the App. Every experiment and flag uses its default.",
                    )
                    failureStreak = false
                    return@withContext Outcome(null, accessLost = true)
                }
                if (!response.isSuccessful) return@withContext Outcome(null, accessLost = false)
                failureStreak = false
                Outcome(DetourRemoteConfig.parse(Json.parse(response.body?.string())), accessLost = false)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Not only an IOException: any failure here would fail the launch and leave it never ready.
        if (!failureStreak) {
            log.warn("Could not fetch remote config from $url; using the cached one. (${e.message})")
        }
        failureStreak = true
        Outcome(null, accessLost = false)
    }

    companion object {
        // The key was revoked, or the App lost Experiments or no longer exists. A cached config would
        // keep assigning variants whose exposures the backend rejects, so it is dropped for the defaults.
        val ACCESS_LOST_STATUSES = setOf(401, 403, 404)
    }
}
