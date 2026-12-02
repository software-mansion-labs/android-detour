package com.swmansion.detour.experiments

import com.swmansion.detour.storage.DetourStorage

/** Receives every event in place of Detour. */
fun interface DetourExperimentEventListener {
    fun onLogEvent(event: DetourExperimentEvent)
}

/**
 * Configuration for [DetourExperiments.start].
 *
 * @property apiKey The API key of the App, the one in `DetourConfig`.
 * @property appId The App ID, the one in `DetourConfig`.
 * @property registry Every experiment and flag the app declares. A debuggable build warns about a
 *                    declaration it reads that is not here.
 * @property enabled `false` until the user consents: every result is its default, and nothing is
 *                   stored, fetched or sent. Change it later with [DetourExperiments.setEnabled].
 * @property overrides A variant per key. Debuggable builds only; ignored in a release build.
 * @property appVersion The version audience rules match. Defaults to the app's `versionName`.
 * @property firstLaunchTimeoutMs How long the first launch waits for the remote config before it
 *                                uses the defaults. 0 to 10 000 ms.
 * @property refreshTimeoutMs How long a launch with a cached config waits for a newer one. 0 to
 *                            10 000 ms.
 * @property devEvents `false` drops the events of a debuggable build. Not read with [onLogEvent].
 * @property storage The `storage` of your `DetourConfig`, if it has one, so both SDKs keep the same
 *                   device id. Defaults to SharedPreferences. After `Detour.initialize()`, the device
 *                   id always comes from the storage of `DetourConfig`.
 * @property onLogEvent Receives every exposure and outcome instead of Detour, on a background thread.
 */
data class DetourExperimentsConfig @JvmOverloads constructor(
    val apiKey: String,
    val appId: String,
    val registry: List<DetourDeclaration> = emptyList(),
    val enabled: Boolean = true,
    val overrides: Map<String, String> = emptyMap(),
    val appVersion: String? = null,
    val firstLaunchTimeoutMs: Long = SessionTiming.DEFAULT_FIRST_LAUNCH_TIMEOUT_MS,
    val refreshTimeoutMs: Long = SessionTiming.DEFAULT_REFRESH_TIMEOUT_MS,
    val devEvents: Boolean = true,
    val storage: DetourStorage? = null,
    val onLogEvent: DetourExperimentEventListener? = null,
) {
    /** Builder for Java callers. */
    class Builder(private val apiKey: String, private val appId: String) {
        private var registry: List<DetourDeclaration> = emptyList()
        private var enabled = true
        private var overrides: Map<String, String> = emptyMap()
        private var appVersion: String? = null
        private var firstLaunchTimeoutMs = SessionTiming.DEFAULT_FIRST_LAUNCH_TIMEOUT_MS
        private var refreshTimeoutMs = SessionTiming.DEFAULT_REFRESH_TIMEOUT_MS
        private var devEvents = true
        private var storage: DetourStorage? = null
        private var onLogEvent: DetourExperimentEventListener? = null

        fun registry(value: List<DetourDeclaration>) = apply { registry = value }
        fun enabled(value: Boolean) = apply { enabled = value }
        fun overrides(value: Map<String, String>) = apply { overrides = value }
        fun appVersion(value: String?) = apply { appVersion = value }
        fun firstLaunchTimeoutMs(value: Long) = apply { firstLaunchTimeoutMs = value }
        fun refreshTimeoutMs(value: Long) = apply { refreshTimeoutMs = value }
        fun devEvents(value: Boolean) = apply { devEvents = value }
        fun storage(value: DetourStorage?) = apply { storage = value }
        fun onLogEvent(value: DetourExperimentEventListener?) = apply { onLogEvent = value }

        fun build() = DetourExperimentsConfig(
            apiKey, appId, registry, enabled, overrides, appVersion, firstLaunchTimeoutMs,
            refreshTimeoutMs, devEvents, storage, onLogEvent,
        )
    }
}
