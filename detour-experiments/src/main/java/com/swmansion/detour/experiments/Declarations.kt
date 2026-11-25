package com.swmansion.detour.experiments

/** When an exposure is logged for a declaration. */
enum class DetourExposureMode {
    /** The first time the result is read, and again whenever its variant changes. */
    AUTO,

    /** Only when `logExposure()` is called. */
    MANUAL,
}

/** An experiment or a feature flag the app reads. */
sealed interface DetourDeclaration {
    val key: String
    val variants: List<String>
    val exposure: DetourExposureMode
    val payloads: Map<String, Map<String, Any?>>
}

/**
 * An A/B/n experiment. `A` is the control variant.
 *
 * @property metrics The outcome metrics the experiment reports, for the dashboard.
 * @property payloads A JSON object per variant. A payload set on the dashboard wins.
 */
data class DetourExperiment @JvmOverloads constructor(
    override val key: String,
    override val variants: List<String> = DEFAULT_VARIANTS,
    override val exposure: DetourExposureMode = DetourExposureMode.AUTO,
    val metrics: List<String> = emptyList(),
    override val payloads: Map<String, Map<String, Any?>> = emptyMap(),
) : DetourDeclaration

/** A feature flag. `A` is the flag off, any other variant is it on. */
data class DetourFlag @JvmOverloads constructor(
    override val key: String,
    override val variants: List<String> = DEFAULT_VARIANTS,
    val defaultVariant: String = "A",
    override val exposure: DetourExposureMode = DetourExposureMode.AUTO,
    override val payloads: Map<String, Map<String, Any?>> = emptyMap(),
) : DetourDeclaration

internal val DEFAULT_VARIANTS = listOf("A", "B")

/** Why a device got its variant. [wireName] is the value the dashboard receives. */
enum class DetourAssignmentSource(val wireName: String) {
    DEV_OVERRIDE("devOverride"),
    REMOTE("remote"),
    PAUSED("paused"),
    UNTARGETED("untargeted"),
    NOT_ENROLLED("notEnrolled"),
    REMOTE_WINNER("remoteWinner"),
    UNDECLARED("undeclared"),
    DEFAULT("default");

    // Only these sources mean the device is in a variant group. Counting the others would inflate a group.
    internal val sendsExposure: Boolean
        get() = this == REMOTE || this == DEV_OVERRIDE

    internal companion object {
        fun fromWireName(name: String?): DetourAssignmentSource? = entries.firstOrNull { it.wireName == name }
    }
}

/** An event Detour Experiments logs. */
sealed interface DetourExperimentEvent {
    val experimentKey: String
    val variant: String
    val source: DetourAssignmentSource

    /** When it happened, in ms since the epoch. */
    val timestamp: Long

    /** Whether it comes from a debuggable build. */
    val isDev: Boolean
}

data class DetourExposureEvent(
    override val experimentKey: String,
    override val variant: String,
    override val source: DetourAssignmentSource,
    val configVersion: Double?,
    override val timestamp: Long,
    override val isDev: Boolean,
) : DetourExperimentEvent

data class DetourOutcomeEvent(
    override val experimentKey: String,
    override val variant: String,
    override val source: DetourAssignmentSource,
    override val timestamp: Long,
    val metric: String,
    val value: Double?,
    val step: Int?,
    override val isDev: Boolean,
) : DetourExperimentEvent
