package com.swmansion.detour.experiments

// Taken once per process and never updated, so a variant or flag cannot change in front of the user.
internal data class Session(
    val deviceId: String?,
    val remoteConfig: DetourRemoteConfig?,
    val attributes: DeviceAttributes,
)

internal data class SessionReadiness(
    val deviceIdRead: Boolean = false,
    val configRead: Boolean = false,
    val hasConfig: Boolean = false,
    val fetchSettled: Boolean = false,
    val firstLaunchBudgetElapsed: Boolean = false,
    val refreshBudgetElapsed: Boolean = false,
    val storageDeadlineElapsed: Boolean = false,
)

internal object SessionTiming {
    const val STORAGE_DEADLINE_MS = 3_000L
    const val DEFAULT_FIRST_LAUNCH_TIMEOUT_MS = 400L
    const val DEFAULT_REFRESH_TIMEOUT_MS = 0L

    // Without a cap, a large budget and a hanging fetch would keep the defaults on screen for good.
    const val MAX_NETWORK_WAIT_MS = 10_000L

    fun budgetMs(requested: Long): Long = requested.coerceIn(0L, MAX_NETWORK_WAIT_MS)

    // A session needs the device id and the cached config, so both reads come before the fetch.
    // The storage deadline ends that wait when storage does not answer.
    fun isReady(readiness: SessionReadiness): Boolean {
        if (!readiness.deviceIdRead || !readiness.configRead) return readiness.storageDeadlineElapsed
        if (readiness.fetchSettled) return true
        return if (readiness.hasConfig) readiness.refreshBudgetElapsed else readiness.firstLaunchBudgetElapsed
    }
}
