package com.swmansion.detour.experiments

import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// One started DetourExperiments. Public methods may be called from any thread; the state they
// change lives on `env.dispatcher`, which runs one coroutine at a time.
internal class ExperimentsRuntime(
    private val config: DetourExperimentsConfig,
    private val env: ExperimentsEnvironment,
    private val ready: MutableStateFlow<Boolean> = MutableStateFlow(false),
) {
    private val log = ExperimentsLog(env.debuggable)
    private val scope = CoroutineScope(
        SupervisorJob() + env.dispatcher + CoroutineExceptionHandler { _, error ->
            log.error("Unexpected error: ${error.message}")
        },
    )
    private val endpoints = ExperimentsEndpoints(env.baseUrl)
    private val headers = ExperimentsHttp.headers(config.apiKey, config.appId)
    private val overrides = if (env.debuggable) config.overrides else emptyMap()
    private val registeredKeys = config.registry.map { it.key }.toSet()
    private val cache = RemoteConfigCache(env.storage, config.appId)
    private val fetcher =
        RemoteConfigFetcher(scope, env.io, env.http, endpoints.remoteConfig, headers, cache, log, mayStore = { enabled })
    private val ownAttributes by lazy { env.attributes() }

    @Volatile
    private var enabled = config.enabled

    // Process-wide and frozen once taken. Ignored while disabled.
    @Volatile
    private var session: Session? = null

    @Volatile
    private var forcedVariants: Map<String, String> = emptyMap()

    @Volatile
    private var sink: EventSink? = null

    private var launchJob: Job? = null
    private var unsubscribeForeground: (() -> Unit)? = null
    private val sentExposures = HashSet<String>()

    // Exposures requested before the session started, by key: sent against the final assignment.
    private val heldExposures = LinkedHashMap<String, DetourDeclaration>()

    val pendingCount: Int get() = sink?.pendingCount ?: 0

    val droppedCount: Int get() = sink?.droppedCount ?: 0

    fun start() {
        if (config.apiKey.isBlank()) log.error("No API key: pass the apiKey of your DetourConfig.")
        if (config.appId.isBlank()) log.error("No App ID: pass the appId of your DetourConfig.")
        ready.value = isResolved()
        scope.launch { applyEnabled() }
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        ready.value = isResolved()
        scope.launch { applyEnabled() }
    }

    fun experiment(declaration: DetourExperiment): ExperimentResult {
        warnIfUnregistered(declaration)
        val active = activeSession()
        val resolved = isResolved()
        val assignment = Assignment.resolveExperiment(
            deviceId = active?.deviceId,
            key = declaration.key,
            variants = declaration.variants,
            overrides = overrides,
            forcedVariants = forcedVariants,
            remoteConfig = active?.remoteConfig,
            attributes = active?.attributes ?: DeviceAttributes(),
            log = log,
        )
        val payload = Assignment.resolvePayload(
            declaration.payloads[assignment.variant],
            active?.remoteConfig?.experiments?.get(declaration.key)?.payload(assignment.variant),
        )
        val result = ExperimentResult(
            key = declaration.key,
            variant = assignment.variant,
            payload = payload,
            source = assignment.source,
            isResolved = resolved,
            exposure = { requestExposure(declaration, assignment, resolved) },
            outcome = { metric, value, step -> logOutcome(declaration, assignment, resolved, metric, value, step) },
        )
        if (declaration.exposure == DetourExposureMode.AUTO) requestExposure(declaration, assignment, resolved)
        return result
    }

    fun flag(declaration: DetourFlag): FlagResult {
        warnIfUnregistered(declaration)
        val active = activeSession()
        val resolved = isResolved()
        val assignment = resolveFlag(declaration, active)
        val payload = Assignment.resolvePayload(
            declaration.payloads[assignment.variant],
            active?.remoteConfig?.flags?.get(declaration.key)?.payload(assignment.variant),
        )
        val result = FlagResult(
            key = declaration.key,
            variant = assignment.variant,
            payload = payload,
            source = assignment.source,
            isResolved = resolved,
            exposure = { requestExposure(declaration, assignment, resolved) },
        )
        if (declaration.exposure == DetourExposureMode.AUTO) requestExposure(declaration, assignment, resolved)
        return result
    }

    fun handleUrl(url: String): Boolean {
        if (!env.debuggable) return false
        val forced = CaptureLink.parseForcedVariants(url)
        if (forced.isEmpty()) return false
        synchronized(this) { forcedVariants = forcedVariants + forced }
        return true
    }

    suspend fun refreshRemoteConfig(): DetourRemoteConfigRefreshResult = withContext(env.dispatcher) {
        if (!enabled) DetourRemoteConfigRefreshResult(changed = false, config = null) else fetcher.refresh()
    }

    suspend fun flush() = withContext(env.dispatcher) {
        if (enabled) sink?.flush()
    }

    suspend fun clearData() = withContext(env.dispatcher) {
        // A refresh in flight would store its config after the clear. A request gives up after 8 s.
        fetcher.whenSettled()
        val current = sink
        if (current != null) {
            current.clear()
        } else {
            EventOutbox.removeStored(env.storage, EventSink.OUTBOX_STORAGE_KEY, "[]")
            EventOutbox.removeStored(env.storage, EventSink.OUTCOME_OUTBOX_STORAGE_KEY, "[]")
        }
        cache.clear()
    }

    // While disabled the defaults are final: an exposure is not held for a later session.
    private fun isResolved(): Boolean = !enabled || session != null

    private fun activeSession(): Session? = if (enabled) session else null

    private fun resolveFlag(declaration: DetourFlag, active: Session?): ResolvedAssignment =
        Assignment.resolveFlag(
            deviceId = active?.deviceId,
            key = declaration.key,
            variants = declaration.variants,
            defaultVariant = declaration.defaultVariant,
            overrides = overrides,
            forcedVariants = forcedVariants,
            remoteConfig = active?.remoteConfig,
            attributes = active?.attributes ?: DeviceAttributes(),
            log = log,
        )

    private fun resolveNow(declaration: DetourDeclaration): ResolvedAssignment {
        val active = activeSession()
        return when (declaration) {
            is DetourFlag -> resolveFlag(declaration, active)
            is DetourExperiment -> Assignment.resolveExperiment(
                deviceId = active?.deviceId,
                key = declaration.key,
                variants = declaration.variants,
                overrides = overrides,
                forcedVariants = forcedVariants,
                remoteConfig = active?.remoteConfig,
                attributes = active?.attributes ?: DeviceAttributes(),
                log = log,
            )
        }
    }

    private fun warnIfUnregistered(declaration: DetourDeclaration) {
        if (declaration.key in registeredKeys) return
        log.warnOnce(
            "unregistered:${declaration.key}",
            "\"${declaration.key}\" is not in the registry passed to DetourExperiments.start(). " +
                "Add it: the registry should list every experiment and flag the app reads.",
        )
    }

    // Reconciles the state with `enabled`, which may have changed again since this was posted.
    private fun applyEnabled() {
        if (enabled) {
            if (session == null && launchJob?.isActive != true) startLaunch()
            // With `onLogEvent`, events go to the app instead, so no outbox is read or written.
            if (config.onLogEvent == null) {
                val current = sink ?: createSink().also { sink = it }
                current.resume()
                scope.launch { current.flush() }
            }
            if (unsubscribeForeground == null) {
                unsubscribeForeground = env.subscribeForeground { scope.launch { onForeground() } }
            }
        } else {
            // Consent withdrawn: no more reads, writes, waits or sends for it.
            launchJob?.cancel()
            launchJob = null
            sink?.stop()
            unsubscribeForeground?.invoke()
            unsubscribeForeground = null
            heldExposures.clear()
        }
        ready.value = isResolved()
    }

    private fun startLaunch() {
        val launch = Launch(
            cache = cache,
            fetcher = fetcher,
            deviceId = env.deviceId,
            attributes = env.attributes,
            firstLaunchTimeoutMs = config.firstLaunchTimeoutMs,
            refreshTimeoutMs = config.refreshTimeoutMs,
        )
        launchJob = scope.launch { onSessionStarted(launch.awaitSession()) }
    }

    private fun onSessionStarted(started: Session) {
        launchJob = null
        if (session == null) session = started
        ready.value = isResolved()
        if (!enabled) return
        val held = heldExposures.values.toList()
        heldExposures.clear()
        for (declaration in held) emitExposure(declaration.key, resolveNow(declaration))
    }

    // A fetch only prepares the next cold start: this launch keeps its session.
    private suspend fun onForeground() {
        if (!enabled) return
        scope.launch { fetcher.refresh() }
        sink?.flush()
    }

    private fun createSink() = EventSink(
        scope = scope,
        storage = env.storage,
        endpoints = endpoints,
        send = { url, events -> ExperimentsHttp.postEvents(env.http, env.io, url, headers, events, env.now) },
        // The id the session assigned variants on: `Detour.initialize()` with another storage may
        // change the id the Detour SDK gives later, and events must match the bucketing.
        deviceId = { session?.deviceId ?: env.deviceId() },
        sendsDevEvents = config.devEvents,
        attributes = { session?.attributes ?: ownAttributes },
        now = env.now,
        log = log,
        onError = ::onEventRefused,
    )

    private fun onEventRefused(error: Throwable, item: JsonObject) {
        log.warn("An event was not sent: ${error.message} (${item.get("experimentKey") ?: item.get("event")})")
    }

    private fun requestExposure(declaration: DetourDeclaration, assignment: ResolvedAssignment, resolved: Boolean) {
        scope.launch {
            if (!enabled) return@launch
            when {
                resolved -> emitExposure(declaration.key, assignment)
                session != null -> emitExposure(declaration.key, resolveNow(declaration))
                else -> heldExposures[declaration.key] = declaration
            }
        }
    }

    private fun emitExposure(key: String, assignment: ResolvedAssignment) {
        if (!assignment.source.sendsExposure) return
        if (!sentExposures.add("$key\u0000${assignment.variant}\u0000${assignment.source.wireName}")) return
        deliver(
            DetourExposureEvent(
                experimentKey = key,
                variant = assignment.variant,
                source = assignment.source,
                configVersion = activeSession()?.remoteConfig?.version,
                timestamp = env.now(),
                isDev = env.debuggable,
            ),
        )
    }

    private fun logOutcome(
        declaration: DetourExperiment,
        assignment: ResolvedAssignment,
        resolved: Boolean,
        metric: String,
        value: Double?,
        step: Int?,
    ) {
        val trimmed = metric.trim()
        if (trimmed.isEmpty()) return
        OutcomeRules.problem(value, step)?.let {
            log.warn("Outcome \"$trimmed\" dropped: $it.")
            return
        }
        // A result read before the session started holds the default: like its exposure, the
        // outcome takes the variant of now.
        val current = if (resolved) assignment else resolveNow(declaration)
        val event = DetourOutcomeEvent(
            experimentKey = declaration.key,
            variant = current.variant,
            source = current.source,
            timestamp = env.now(),
            metric = trimmed,
            value = value,
            step = step,
            isDev = env.debuggable,
        )
        scope.launch { if (enabled) deliver(event) }
    }

    private fun deliver(event: DetourExperimentEvent) {
        val listener = config.onLogEvent
        if (listener == null) {
            sink?.log(event)
            return
        }
        try {
            listener.onLogEvent(event)
        } catch (e: Exception) {
            log.warn("onLogEvent threw: ${e.message}")
        }
    }
}
