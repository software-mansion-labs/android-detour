package com.swmansion.detour.experiments

/**
 * The variant of an experiment for this device.
 *
 * @property payload The JSON object of [variant]: the dashboard's, else the declared one.
 * @property isResolved `false` before the session started: [variant] is then the control. Read the
 *                      result again once [DetourExperiments.isReady] is `true`.
 */
class ExperimentResult internal constructor(
    val key: String,
    val variant: String,
    val payload: Map<String, Any?>?,
    val source: DetourAssignmentSource,
    val isResolved: Boolean,
    private val exposure: () -> Unit,
    private val outcome: (metric: String, value: Double?, step: Int?) -> Unit,
) {
    /**
     * Logs that the user saw [variant]. Needed only with [DetourExposureMode.MANUAL]. Before the
     * session started, it is held and logged against the final variant.
     */
    fun logExposure() = exposure()

    /**
     * Logs an outcome of the experiment, as a Detour App Event. On a result read before the
     * session started, it is logged against the variant the device has when this is called.
     *
     * @param metric An App Event name: it matches `^[a-z0-9_]{1,64}$`, does not start with `af_` or
     *               `dt_`, and is not `opened_via_universal_link`. Any other name is dropped.
     * @param value A finite number, such as a revenue.
     * @param step An integer from 1 to 50, for a funnel.
     */
    @JvmOverloads
    fun logOutcome(metric: String, value: Double? = null, step: Int? = null) = outcome(metric, value, step)

    override fun toString() = "ExperimentResult(key=$key, variant=$variant, source=$source, isResolved=$isResolved)"
}

/**
 * The variant of a flag for this device. [isEnabled] is every variant but `A`.
 *
 * @property isResolved `false` before the session started: [variant] is then the flag's default.
 */
class FlagResult internal constructor(
    val key: String,
    val variant: String,
    val payload: Map<String, Any?>?,
    val source: DetourAssignmentSource,
    val isResolved: Boolean,
    private val exposure: () -> Unit,
) {
    val isEnabled: Boolean get() = variant != "A"

    /** Logs that the user saw the flag. Needed only with [DetourExposureMode.MANUAL]. */
    fun logExposure() = exposure()

    override fun toString() = "FlagResult(key=$key, variant=$variant, source=$source, isResolved=$isResolved)"
}

internal object OutcomeRules {
    // Copy of the backend schema; change both together.
    const val MAX_STEP = 50

    fun problem(value: Double?, step: Int?): String? {
        if (value != null && !value.isFinite()) return "value must be a finite number (received $value)"
        if (step != null && step !in 1..MAX_STEP) return "step must be an integer from 1 to $MAX_STEP (received $step)"
        return null
    }
}
