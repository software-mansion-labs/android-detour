package com.swmansion.detour.identifiers

import android.util.Log
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.swmansion.detour.api.HttpClient
import com.swmansion.detour.consent.GateDecision
import com.swmansion.detour.consent.SdkConfig
import com.swmansion.detour.models.AdvertisingId
import com.swmansion.detour.models.AppSetId
import com.swmansion.detour.storage.DetourStorage
import com.swmansion.detour.storage.StorageKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/**
 * The identifiers the SDK may send now, after the consent gate and the reader's own checks.
 * [unknownFields] lists the ones it cannot know now (the gate waits, no `sdk/config` yet, a failed
 * or slow read), so the server keeps what it has. One that is null and not listed is known to be
 * absent and is cleared.
 */
internal data class DeviceIdentifiers(
    val advertisingId: AdvertisingId? = null,
    val appSetId: AppSetId? = null,
    val unknownFields: Set<String> = emptySet(),
) {

    /** Each identifier the SDK has, as its JSON value, by request field name. */
    fun encodedFields(): Map<String, String> = buildMap {
        advertisingId?.let { put(ADVERTISING_ID_FIELD, HttpClient.gson.toJson(it)) }
        appSetId?.let { put(APP_SET_ID_FIELD, HttpClient.gson.toJson(it)) }
    }

    companion object {
        const val ADVERTISING_ID_FIELD = "advertising_id"
        const val APP_SET_ID_FIELD = "app_set_id"
        val NONE = DeviceIdentifiers()
    }
}

internal enum class ReadDecision {
    READ,

    /** Known to be off (no consent, the flag is off), so the server clears what it has. */
    SKIP,

    /** The gate waits or the flags are not known yet, so the server keeps what it has. */
    UNKNOWN,
}

/** [config] is null before the first `sdk/config` answer, when the flags are not known. */
internal fun readDecision(flag: String, gate: GateDecision, config: SdkConfig?): ReadDecision = when (gate) {
    GateDecision.WAIT -> ReadDecision.UNKNOWN
    GateDecision.DROP -> ReadDecision.SKIP
    GateDecision.SEND -> when {
        config == null -> ReadDecision.UNKNOWN
        config.isOn(flag) -> ReadDecision.READ
        else -> ReadDecision.SKIP
    }
}

/**
 * Sends identifiers that appear, change or go away after the first deferred match to
 * `sdk/device-identifiers`. One request at a time; a field goes out only when it differs from what
 * the server last answered for, so most launches send nothing. A send that failed is tried again
 * while the app stays in the foreground.
 */
internal class DeviceIdentifiersReporter(
    private val storage: DetourStorage,
    private val canSend: suspend () -> Boolean,
    private val current: suspend () -> DeviceIdentifiers,
    private val deviceId: suspend () -> String,
    /** `true` once the server answered for good; `false` tries again later. */
    private val send: suspend (JsonObject) -> Boolean,
    private val scope: CoroutineScope,
    private val isInForeground: () -> Boolean,
    private val retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
) {
    // Holds hashes, not the identifiers, and the device ID they were sent for: a storage restored
    // from another install has a new device ID, so that install sends them again.
    private class Sent(
        @SerializedName("device_id") val deviceId: String,
        @SerializedName("hashes") val hashes: Map<String, String>,
    )

    private val mutex = Mutex()
    private val retryLock = Any()
    private var retryCount = 0
    private var retryJob: Job? = null

    suspend fun sync() {
        if (syncOnce()) retryLater()
    }

    /** Called when the app comes to the foreground: retries start again from the first delay. */
    fun startVisit() {
        synchronized(retryLock) { retryCount = 0 }
        scope.launch { sync() }
    }

    /** Called when the app leaves the foreground. */
    fun stopRetries() = synchronized(retryLock) {
        retryJob?.cancel()
        retryJob = null
    }

    private fun retryLater() = synchronized(retryLock) {
        if (retryJob != null || !isInForeground() || retryCount >= retryDelaysMs.size) return@synchronized
        val delayMs = retryDelaysMs[retryCount++]
        retryJob = scope.launch {
            delay(delayMs)
            synchronized(retryLock) { retryJob = null }
            sync()
        }
    }

    /** True when the request did not reach the server or the server asked to try later. */
    private suspend fun syncOnce(): Boolean = mutex.withLock {
        try {
            if (!canSend()) return@withLock false
            val deviceId = deviceId()
            val identifiers = current()
            val (fields, hashes) = changes(identifiers.encodedFields(), identifiers.unknownFields, loadSent(deviceId))
            if (fields.size() == 0) return@withLock false
            fields.addProperty("device_id", deviceId)
            // Stored also after a rejection, so a value the server will not take is not sent on every launch.
            val isAnswered = send(fields)
            if (isAnswered) {
                storage.setItem(StorageKeys.SENT_DEVICE_IDENTIFIERS, HttpClient.gson.toJson(Sent(deviceId, hashes)))
            }
            !isAnswered
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[Detour:ATTRIBUTION] Failed to send device identifiers", e)
            false
        }
    }

    /**
     * Called once the server answered the first match: the identifiers it carried are on the
     * server, so the next sync does not send them again.
     */
    suspend fun markSent(identifiers: DeviceIdentifiers, deviceId: String) = mutex.withLock {
        val hashes = changes(identifiers.encodedFields(), emptySet(), emptyMap()).second
        if (hashes.isEmpty()) return@withLock
        try {
            val merged = loadSent(deviceId) + hashes
            storage.setItem(StorageKeys.SENT_DEVICE_IDENTIFIERS, HttpClient.gson.toJson(Sent(deviceId, merged)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[Detour:ATTRIBUTION] Failed to note the identifiers sent with the match", e)
        }
    }

    private suspend fun loadSent(deviceId: String): Map<String, String> {
        val raw = storage.getItem(StorageKeys.SENT_DEVICE_IDENTIFIERS)?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        val sent = runCatching { HttpClient.gson.fromJson(raw, Sent::class.java) }.getOrNull()
        return sent?.takeIf { it.deviceId == deviceId }?.hashes.orEmpty()
    }

    companion object {
        private const val TAG = "Detour"

        // The backend waits for a late advertising ID only for a while before the install postback,
        // so a failed send is tried again on this visit, with a growing gap, about 2 min in all. The
        // next visit starts again.
        val RETRY_DELAYS_MS = listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L)

        // After the first match, so the server has the install to attach them to; only as mmp,
        // because the server keeps nothing from core.
        internal fun canSend(isStarted: Boolean, isMatchInFlight: Boolean, isFirstLaunch: Boolean, sdkPackage: String) =
            isStarted && !isMatchInFlight && !isFirstLaunch && sdkPackage == "mmp"

        /**
         * The fields to send (a value, or JSON null to clear one sent before) and the hashes to
         * store once the server answered. An unknown field keeps its hash, so it is neither sent nor
         * cleared.
         */
        internal fun changes(
            current: Map<String, String>,
            unknown: Set<String>,
            sentHashes: Map<String, String>,
        ): Pair<JsonObject, Map<String, String>> {
            val fields = JsonObject()
            val hashes = current.mapValues { (_, json) -> sha256(json) }.toMutableMap()
            for ((name, json) in current) {
                if (sentHashes[name] != hashes[name]) fields.add(name, JsonParser.parseString(json))
            }
            for ((name, sentHash) in sentHashes - current.keys) {
                if (name in unknown) hashes[name] = sentHash else fields.add(name, JsonNull.INSTANCE)
            }
            return fields to hashes
        }

        private fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
