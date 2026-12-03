package com.swmansion.detour.experiments

internal data class ResolvedAssignment(val variant: String, val source: DetourAssignmentSource)

internal enum class RuleKind { EXPERIMENT, FLAG }

// The order: forced, override, winner, paused, audience, no device id, rollout, bucket, and last
// a variant the build does not declare. The flag version of each step is in `resolveFlag`.
internal object Assignment {

    fun controlVariant(variants: List<String>?): String {
        if (variants.isNullOrEmpty() || "A" in variants) return "A"
        return variants[0]
    }

    // A rule without weights splits evenly: an experiment over every variant, a flag over all but A.
    // Keep in sync with the dashboard's `splitWeights`.
    fun ruleWeights(variants: List<String>, weights: Map<String, Double>?, kind: RuleKind): Map<String, Double> {
        if (weights != null && variants.any { (weights[it] ?: 0.0) > 0 }) return weights
        return variants.associateWith { if (kind == RuleKind.FLAG && it == "A") 0.0 else 1.0 }
    }

    fun bucketVariant(bucket: Int, variants: List<String>, weights: Map<String, Double>?, kind: RuleKind): String =
        Bucketing.bucketToMultiVariant(bucket, variants, ruleWeights(variants, weights, kind))

    // Enrollment uses its own hash, so raising the rollout does not change anyone's variant.
    fun isEnrolled(deviceId: String, key: String, rolloutPercent: Double): Boolean =
        Bucketing.enrollmentBucket(deviceId, key) < rolloutPercent

    // The winner comes before the audience: every device gets it.
    fun applyRemoteRule(
        deviceId: String?,
        key: String,
        rule: RemoteRule,
        kind: RuleKind,
        held: String,
        undecided: String,
        attributes: DeviceAttributes,
    ): ResolvedAssignment {
        if (!rule.winner.isNullOrEmpty()) return ResolvedAssignment(rule.winner, DetourAssignmentSource.REMOTE_WINNER)
        if (!rule.enabled) return ResolvedAssignment(held, DetourAssignmentSource.PAUSED)
        if (!Audience.matches(rule.audience, attributes)) return ResolvedAssignment(held, DetourAssignmentSource.UNTARGETED)
        if (deviceId == null) return ResolvedAssignment(undecided, DetourAssignmentSource.DEFAULT)
        if (!isEnrolled(deviceId, key, rule.rolloutPercent)) return ResolvedAssignment(held, DetourAssignmentSource.NOT_ENROLLED)
        val variant = bucketVariant(Bucketing.bucket(deviceId, key), rule.variants, rule.variantWeights, kind)
        return ResolvedAssignment(variant, DetourAssignmentSource.REMOTE)
    }

    // A variant added on the dashboard after the build shipped is held on control and logs no exposure.
    fun holdUndeclared(
        key: String,
        assignment: ResolvedAssignment,
        variants: List<String>?,
        control: String,
        log: ExperimentsLog,
    ): ResolvedAssignment {
        if (variants == null || assignment.variant in variants) return assignment
        log.warnOnce(
            "undeclared-variant:$key",
            "\"$key\" resolved to variant \"${assignment.variant}\", which this build does not declare " +
                "(${variants.joinToString(", ")}). It stays on $control and logs no exposure.",
        )
        return ResolvedAssignment(control, DetourAssignmentSource.UNDECLARED)
    }

    // A forced variant comes from an untrusted link, so one the experiment never declared is ignored.
    fun resolveExperiment(
        deviceId: String?,
        key: String,
        variants: List<String>?,
        overrides: Map<String, String> = emptyMap(),
        forcedVariants: Map<String, String> = emptyMap(),
        remoteConfig: DetourRemoteConfig? = null,
        attributes: DeviceAttributes = DeviceAttributes(),
        log: ExperimentsLog = ExperimentsLog.SILENT,
    ): ResolvedAssignment {
        val control = controlVariant(variants)
        val decided = run {
            val forced = forcedVariants[key]
            if (!forced.isNullOrEmpty() && (variants == null || forced in variants)) {
                return@run ResolvedAssignment(forced, DetourAssignmentSource.DEV_OVERRIDE)
            }
            val override = overrides[key]
            if (!override.isNullOrEmpty()) return@run ResolvedAssignment(override, DetourAssignmentSource.DEV_OVERRIDE)

            val rule = remoteConfig?.experiments?.get(key)
                ?: return@run ResolvedAssignment(control, DetourAssignmentSource.DEFAULT)
            val ruleControl = controlVariant(variants ?: rule.variants)
            applyRemoteRule(deviceId, key, rule, RuleKind.EXPERIMENT, ruleControl, ruleControl, attributes)
        }
        return holdUndeclared(key, decided, variants, control, log)
    }

    // Unlike an experiment: a held flag is A, an override it does not declare is skipped rather
    // than held, and a device with no id gets the flag's default.
    fun resolveFlag(
        deviceId: String?,
        key: String,
        variants: List<String> = DEFAULT_VARIANTS,
        defaultVariant: String = "A",
        overrides: Map<String, String> = emptyMap(),
        forcedVariants: Map<String, String> = emptyMap(),
        remoteConfig: DetourRemoteConfig? = null,
        attributes: DeviceAttributes = DeviceAttributes(),
        log: ExperimentsLog = ExperimentsLog.SILENT,
    ): ResolvedAssignment {
        forcedVariants[key]?.let { if (it in variants) return ResolvedAssignment(it, DetourAssignmentSource.DEV_OVERRIDE) }
        overrides[key]?.let { if (it in variants) return ResolvedAssignment(it, DetourAssignmentSource.DEV_OVERRIDE) }

        val rule = remoteConfig?.flags?.get(key) ?: return ResolvedAssignment(defaultVariant, DetourAssignmentSource.DEFAULT)
        val assignment = applyRemoteRule(deviceId, key, rule, RuleKind.FLAG, held = "A", undecided = defaultVariant, attributes)
        return holdUndeclared(key, assignment, variants, "A", log)
    }

    // A payload from the remote config wins when it is an object. Otherwise the declared one is used.
    fun resolvePayload(declared: Map<String, Any?>?, remote: com.google.gson.JsonObject?): Map<String, Any?>? =
        remote?.let { Json.toMap(it) } ?: declared
}
