package com.swmansion.detour.experiments

import com.google.gson.JsonObject
import com.swmansion.detour.storage.DetourStorage
import kotlinx.coroutines.CoroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

// Sends exposures to Detour Experiments and outcomes as Detour App Events, each through its own
// outbox. Every method but the counts must run on the outboxes' dispatcher.
internal class EventSink(
    private val scope: CoroutineScope,
    private val storage: DetourStorage?,
    private val endpoints: ExperimentsEndpoints,
    private val send: suspend (url: String, events: List<JsonObject>) -> TransportResult,
    private val deviceId: suspend () -> String,
    private val sendsDevEvents: Boolean,
    // Inside a launch, exposures carry the attributes its audiences were matched against.
    private val attributes: () -> DeviceAttributes,
    private val now: () -> Long,
    private val log: ExperimentsLog,
    // A refused item. Not retried: resending the same item cannot help.
    private val onError: (Throwable, JsonObject) -> Unit = { error, _ -> log.warn("An event was not sent: ${error.message}") },
) {
    private val exposures = outbox(
        storageKey = OUTBOX_STORAGE_KEY,
        batchSize = EventOutbox.MAX_BATCH_SIZE,
        url = endpoints.exposures,
        // The id is not stored with a queued item: the Detour SDK owns it, so it is added at send time.
        toWire = { item, id -> item.deepCopy().apply { addProperty("deviceId", id) } },
        keep = ::isSendableExposure,
        timestampOf = { Json.double(it.get("timestamp"))?.toLong() },
    )

    private val outcomes = outbox(
        storageKey = OUTCOME_OUTBOX_STORAGE_KEY,
        batchSize = MAX_APP_EVENT_BATCH_SIZE,
        url = endpoints.appEvents,
        toWire = { item, id -> (item.get("appEvent") as JsonObject).deepCopy().apply { addProperty("device_id", id) } },
        keep = { it.get("appEvent") is JsonObject },
        timestampOf = { Json.double((it.get("event") as? JsonObject)?.get("timestamp"))?.toLong() },
    )

    private fun outbox(
        storageKey: String,
        batchSize: Int,
        url: String,
        toWire: (JsonObject, String) -> JsonObject,
        keep: (JsonObject) -> Boolean,
        timestampOf: (JsonObject) -> Long?,
    ) = EventOutbox(
        scope = scope,
        transport = { items ->
            val id = deviceId()
            send(url, items.map { toWire(it, id) })
        },
        storage = storage,
        storageKey = storageKey,
        encode = { it },
        decode = { element -> (element as? JsonObject)?.takeIf(keep) },
        batchSize = batchSize,
        timestampOf = timestampOf,
        onError = onError,
        now = now,
        log = log,
    )

    init {
        if (!sendsDevEvents) {
            log.warnOnce(
                "dev-events-off",
                "Development events are off: overrides and forced variants show no data. " +
                    "Detour's own events still send.",
            )
        }
    }

    val pendingCount: Int get() = exposures.pendingCount + outcomes.pendingCount

    val droppedCount: Int get() = exposures.droppedCount + outcomes.droppedCount

    fun log(event: DetourExperimentEvent) {
        if (event.isDev && !sendsDevEvents) return
        when (event) {
            is DetourOutcomeEvent -> enqueueOutcome(event)
            is DetourExposureEvent -> exposures.enqueue(exposureItem(event))
        }
    }

    suspend fun flush() {
        exposures.flush()
        outcomes.flush()
    }

    fun stop() {
        exposures.stop()
        outcomes.stop()
    }

    fun resume() {
        exposures.resume()
        outcomes.resume()
    }

    suspend fun clear() {
        exposures.clear()
        outcomes.clear()
    }

    private fun exposureItem(event: DetourExposureEvent): JsonObject = JsonObject().apply {
        attributes().sentFields().forEach { (name, value) -> addProperty(name, value) }
        addProperty("type", "exposure")
        addProperty("experimentKey", event.experimentKey)
        addProperty("variant", event.variant)
        addProperty("source", event.source.wireName)
        event.configVersion?.let { add("configVersion", Json.number(it)) }
        addProperty("timestamp", event.timestamp)
        if (event.isDev) addProperty("isDev", true)
        addProperty("id", UUID.randomUUID().toString())
    }

    private fun enqueueOutcome(event: DetourOutcomeEvent) {
        // Checked here: the server refuses such a name, and the app would see only `onError`.
        eventNameProblem(event.metric)?.let { problem ->
            log.warn("Outcome \"${event.metric}\" dropped: outcomes are App Events, and $problem.")
            return
        }
        outcomes.enqueue(JsonObject().apply {
            add("appEvent", appEvent(event))
            add("event", outcomeJson(event))
        })
    }

    // `event_id` is minted here, not at send time, so a retried batch is deduplicated.
    private fun appEvent(event: DetourOutcomeEvent): JsonObject = JsonObject().apply {
        addProperty("event_id", UUID.randomUUID().toString())
        addProperty("event_name", event.metric)
        addProperty("timestamp", isoTimestamp(event.timestamp))
        addProperty("platform", "android")
        add("data", JsonObject().apply {
            addProperty("experimentKey", event.experimentKey)
            addProperty("variant", event.variant)
            event.value?.let { add("value", Json.number(it)) }
            event.step?.let { addProperty("step", it) }
            if (event.isDev) addProperty("isDev", true)
        })
    }

    private fun outcomeJson(event: DetourOutcomeEvent): JsonObject = JsonObject().apply {
        addProperty("type", "outcome")
        addProperty("experimentKey", event.experimentKey)
        addProperty("variant", event.variant)
        addProperty("source", event.source.wireName)
        addProperty("timestamp", event.timestamp)
        addProperty("metric", event.metric)
        event.value?.let { add("value", Json.number(it)) }
        event.step?.let { addProperty("step", it) }
        if (event.isDev) addProperty("isDev", true)
    }

    companion object {
        // Do not rename: items already queued on a device are read back from these keys.
        const val OUTBOX_STORAGE_KEY = "detour-experiments:event_outbox"
        const val OUTCOME_OUTBOX_STORAGE_KEY = "detour-experiments:outcome_outbox"
        const val MAX_APP_EVENT_BATCH_SIZE = 100

        fun isoTimestamp(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(millis))

        // Only an override may have no config version.
        fun isSendableExposure(stored: JsonObject): Boolean {
            if (stored.has("flagKey")) return false
            if (!Json.isString(stored.get("id")) || !Json.isString(stored.get("experimentKey")) ||
                !Json.isString(stored.get("variant"))
            ) {
                return false
            }
            val source = Json.string(stored.get("source"))
            return Json.isNumber(stored.get("configVersion")) || source == "devOverride" || source == "override"
        }
    }
}
