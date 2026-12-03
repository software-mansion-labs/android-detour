package com.swmansion.detour.experiments

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A/B/n experiments and feature flags, assigned on the Detour device id.
 *
 * ```
 * val promo = DetourExperiment(key = "promo", variants = listOf("A", "B"), metrics = listOf("purchase"))
 *
 * DetourExperiments.start(context, DetourExperimentsConfig(apiKey, appId, registry = listOf(promo)))
 *
 * val result = DetourExperiments.experiment(promo)
 * if (result.variant == "B") showNewPromo()
 * result.logOutcome("purchase", value = 9.99)
 * ```
 *
 * Each launch takes one session: the variants of a process never change in front of the user.
 * A remote config fetched later, on a foreground, is used from the next cold start.
 */
object DetourExperiments {

    private const val TAG = "DetourExperiments"

    @Volatile
    private var runtime: ExperimentsRuntime? = null

    private val ready = MutableStateFlow(false)

    @Volatile
    private var warnedNotStarted = false

    // A consent choice made before `start`. It is the user's, so it wins over `config.enabled`.
    private var enabledBeforeStart: Boolean? = null

    /**
     * `true` once the session of this launch has started, and always while disabled. Before it,
     * every result is its default with `isResolved = false`.
     */
    @JvmStatic
    val isReady: StateFlow<Boolean> = ready.asStateFlow()

    /** The events waiting to be sent. */
    @JvmStatic
    val pendingCount: Int get() = runtime?.pendingCount ?: 0

    /** The events dropped: over the queue limit of 500, or older than 7 days. */
    @JvmStatic
    val droppedCount: Int get() = runtime?.droppedCount ?: 0

    /**
     * Starts the launch: reads the cached config and the device id, and fetches the remote config.
     * Call once, in `Application.onCreate()` or before the first read. Later calls are ignored.
     *
     * Call `Detour.initialize()` first, or pass the same `storage` to both. The storage of
     * `Detour.initialize()` always wins for the device id, so an id this call read from another
     * storage is not the one analytics sends. Exposures and outcomes always carry the id the
     * variants were assigned on.
     */
    @JvmStatic
    fun start(context: Context, config: DetourExperimentsConfig) =
        start(config) { ExperimentsEnvironment.create(context, it) }

    @Synchronized
    internal fun start(config: DetourExperimentsConfig, environment: (DetourExperimentsConfig) -> ExperimentsEnvironment) {
        if (runtime != null) {
            Log.w(TAG, "[Detour:EXPERIMENTS] Already started; this call is ignored.")
            return
        }
        val effective = enabledBeforeStart?.let { config.copy(enabled = it) } ?: config
        val started = ExperimentsRuntime(effective, environment(effective), ready)
        runtime = started
        started.start()
    }

    /** The variant of [declaration] for this device. With [DetourExposureMode.AUTO], logs its exposure. */
    @JvmStatic
    fun experiment(declaration: DetourExperiment): ExperimentResult =
        runtime?.experiment(declaration) ?: notStarted().let {
            ExperimentResult(
                key = declaration.key,
                variant = Assignment.controlVariant(declaration.variants),
                payload = declaration.payloads[Assignment.controlVariant(declaration.variants)],
                source = DetourAssignmentSource.DEFAULT,
                isResolved = false,
                exposure = {},
                outcome = { _, _, _ -> },
            )
        }

    /** The variant of [declaration] for this device. With [DetourExposureMode.AUTO], logs its exposure. */
    @JvmStatic
    fun flag(declaration: DetourFlag): FlagResult =
        runtime?.flag(declaration) ?: notStarted().let {
            FlagResult(
                key = declaration.key,
                variant = declaration.defaultVariant,
                payload = declaration.payloads[declaration.defaultVariant],
                source = DetourAssignmentSource.DEFAULT,
                isResolved = false,
                exposure = {},
            )
        }

    /** Suspends until [isReady]. */
    suspend fun waitUntilReady() {
        ready.first { it }
    }

    /**
     * Consent. `false`: every result is its default, and nothing more is stored, fetched or sent;
     * the session of this launch is ignored. `true` starts the launch, if it has not run.
     * Called before [start], it is remembered and wins over `enabled` in the config.
     */
    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        // Under the lock of `start`, so a choice made while `start` runs is not lost.
        synchronized(this) {
            val started = runtime
            if (started == null) enabledBeforeStart = enabled else started.setEnabled(enabled)
        }
    }

    /**
     * Drops the queued exposures and outcomes and the cached remote config, after a fetch in flight
     * settles. Call [setEnabled] with `false` first. The device id stays: the Detour SDK owns it.
     * Does nothing before [start]: to clear at launch, call [start] with `enabled = false` first.
     */
    suspend fun clearData() {
        runtime?.clearData() ?: notStarted()
    }

    /**
     * Fetches the remote config now. A changed config takes effect from the next cold start.
     * Does nothing while disabled.
     */
    suspend fun refreshRemoteConfig(): DetourRemoteConfigRefreshResult =
        runtime?.refreshRemoteConfig() ?: DetourRemoteConfigRefreshResult(changed = false, config = null)

    /** Sends the queued events now, unless a retry is scheduled. */
    suspend fun flush() {
        runtime?.flush()
    }

    /** [waitUntilReady] for Java callers. [callback] runs on the main thread. */
    @JvmStatic
    fun waitUntilReady(callback: Runnable) {
        callBack(Unit, { waitUntilReady() }) { callback.run() }
    }

    /** [clearData] for Java callers. [callback] runs on the main thread, once the data is dropped. */
    @JvmStatic
    fun clearData(callback: Runnable) {
        callBack(Unit, { clearData() }) { callback.run() }
    }

    /** [refreshRemoteConfig] for Java callers. [callback] runs on the main thread. */
    @JvmStatic
    fun refreshRemoteConfig(callback: RefreshCallback) {
        callBack(
            DetourRemoteConfigRefreshResult(changed = false, config = null),
            { refreshRemoteConfig() },
            callback::onRefreshed,
        )
    }

    /** [flush] for Java callers. [callback] runs on the main thread, once the send has finished. */
    @JvmStatic
    fun flush(callback: Runnable) {
        callBack(Unit, { flush() }) { callback.run() }
    }

    /** Receives the result of [refreshRemoteConfig]. */
    fun interface RefreshCallback {
        fun onRefreshed(result: DetourRemoteConfigRefreshResult)
    }

    private val callbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // The callback always runs, so a Java caller is never left waiting: after a failure it gets [onFailure].
    private fun <T> callBack(onFailure: T, work: suspend () -> T, deliver: (T) -> Unit) {
        callbackScope.launch {
            val result = try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "[Detour:EXPERIMENTS] Unexpected error: ${e.message}", e)
                onFailure
            }
            withContext(Dispatchers.Main) { deliver(result) }
        }
    }

    /**
     * Reads `?detour_experiments_force=<key>:<A-Z>` from a link, which may repeat, and forces those
     * variants for the rest of the process. Debuggable builds only. Returns whether it forced one.
     */
    @JvmStatic
    fun handleUrl(url: String): Boolean = runtime?.handleUrl(url) ?: false

    /** [handleUrl] for the link an intent opens. Call it from `onCreate` and `onNewIntent`. */
    @JvmStatic
    fun handleIntent(intent: Intent?): Boolean = intent?.dataString?.let(::handleUrl) ?: false

    @Synchronized
    internal fun resetForTests() {
        runtime = null
        enabledBeforeStart = null
        warnedNotStarted = false
        ready.value = false
    }

    private fun notStarted() {
        if (warnedNotStarted) return
        warnedNotStarted = true
        Log.w(TAG, "[Detour:EXPERIMENTS] Not started: call DetourExperiments.start() first. Every result is its default.")
    }
}
