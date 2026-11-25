package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private const val KEY = "promo"
private const val DEVICE_ID = "00000000-0000-4000-8000-000000000001"
private val DECLARED = listOf("A", "B", "C", "D")

// The flag's default is B, so "no device id" (the default) differs from a held flag (A).
private const val FLAG_DEFAULT = "B"

// What each rule of the order reads. A case turns on its own rule and every rule after it, so it
// passes only while its own rule is checked first: swapping two rules fails a case.
private data class Rules(
    val forced: String? = null,
    val override: String? = null,
    val winner: String? = null,
    val paused: Boolean = false,
    val outsideAudience: Boolean = false,
    val noDeviceId: Boolean = false,
    val notEnrolled: Boolean = false,
    // Every enrolled device lands here, so the case does not depend on the hash.
    val bucket: String? = null,
)

private val EVERY_LATER_RULE = Rules(
    override = "C",
    winner = "D",
    paused = true,
    outsideAudience = true,
    noDeviceId = true,
    notEnrolled = true,
    bucket = "C",
)

private val ORDER = listOf("override", "winner", "paused", "outsideAudience", "noDeviceId", "notEnrolled", "bucket")

// `first` and every rule after it, from EVERY_LATER_RULE.
private fun from(first: String): Rules {
    val on = ORDER.drop(ORDER.indexOf(first)).toSet()
    val all = EVERY_LATER_RULE
    return Rules(
        override = all.override.takeIf { "override" in on },
        winner = all.winner.takeIf { "winner" in on },
        paused = "paused" in on,
        outsideAudience = "outsideAudience" in on,
        noDeviceId = "noDeviceId" in on,
        notEnrolled = "notEnrolled" in on,
        bucket = all.bucket.takeIf { "bucket" in on },
    )
}

private fun r(variant: String, source: DetourAssignmentSource) = ResolvedAssignment(variant, source)

private class Case(val name: String, val rules: Rules, val experiment: ResolvedAssignment, val flag: ResolvedAssignment)

private val CASES = listOf(
    Case("forced variant", EVERY_LATER_RULE.copy(forced = "B"), r("B", DetourAssignmentSource.DEV_OVERRIDE), r("B", DetourAssignmentSource.DEV_OVERRIDE)),
    Case(
        "a forced variant the build does not declare is skipped",
        EVERY_LATER_RULE.copy(forced = "E"),
        r("C", DetourAssignmentSource.DEV_OVERRIDE),
        r("C", DetourAssignmentSource.DEV_OVERRIDE),
    ),
    Case("override", from("override"), r("C", DetourAssignmentSource.DEV_OVERRIDE), r("C", DetourAssignmentSource.DEV_OVERRIDE)),
    Case("winner", from("winner"), r("D", DetourAssignmentSource.REMOTE_WINNER), r("D", DetourAssignmentSource.REMOTE_WINNER)),
    Case("paused", from("paused"), r("A", DetourAssignmentSource.PAUSED), r("A", DetourAssignmentSource.PAUSED)),
    Case("outside the audience", from("outsideAudience"), r("A", DetourAssignmentSource.UNTARGETED), r("A", DetourAssignmentSource.UNTARGETED)),
    Case("no device id", from("noDeviceId"), r("A", DetourAssignmentSource.DEFAULT), r(FLAG_DEFAULT, DetourAssignmentSource.DEFAULT)),
    Case("outside the rollout", from("notEnrolled"), r("A", DetourAssignmentSource.NOT_ENROLLED), r("A", DetourAssignmentSource.NOT_ENROLLED)),
    Case("bucket", from("bucket"), r("C", DetourAssignmentSource.REMOTE), r("C", DetourAssignmentSource.REMOTE)),
    Case(
        "a bucket the build does not declare is held",
        Rules(bucket = "E"),
        r("A", DetourAssignmentSource.UNDECLARED),
        r("A", DetourAssignmentSource.UNDECLARED),
    ),
    Case(
        "a winner the build does not declare is held",
        from("winner").copy(winner = "E"),
        r("A", DetourAssignmentSource.UNDECLARED),
        r("A", DetourAssignmentSource.UNDECLARED),
    ),
)

private fun remoteConfig(rules: Rules, kind: String): DetourRemoteConfig {
    val variants = DECLARED + "E"
    val rule = JsonObject().apply {
        addProperty("status", "running")
        addProperty("enabled", !rules.paused)
        addProperty("rolloutPercent", if (rules.notEnrolled) 0 else 100)
        add("variants", JsonArray().apply { variants.forEach { add(it) } })
        add("variantWeights", JsonObject().apply { variants.forEach { addProperty(it, if (it == rules.bucket) 1 else 0) } })
        if (rules.winner != null) addProperty("winner", rules.winner) else add("winner", com.google.gson.JsonNull.INSTANCE)
        if (rules.outsideAudience) {
            add("audience", JsonParser.parseString("""[{"attribute":"platform","operator":"is","values":["android"]}]"""))
        }
    }
    val payload = JsonObject().apply {
        addProperty("version", 1)
        addProperty("updatedAt", "2026-11-17T00:00:00.000Z")
        add("experiments", JsonObject())
        add("flags", JsonObject())
        getAsJsonObject(kind).add(KEY, rule)
    }
    return DetourRemoteConfig.parse(payload)!!
}

private fun experiment(rules: Rules) = Assignment.resolveExperiment(
    deviceId = if (rules.noDeviceId) null else DEVICE_ID,
    key = KEY,
    variants = DECLARED,
    overrides = rules.override?.let { mapOf(KEY to it) } ?: emptyMap(),
    forcedVariants = rules.forced?.let { mapOf(KEY to it) } ?: emptyMap(),
    remoteConfig = remoteConfig(rules, "experiments"),
    attributes = DeviceAttributes(platform = "ios"),
)

private fun flag(rules: Rules) = Assignment.resolveFlag(
    deviceId = if (rules.noDeviceId) null else DEVICE_ID,
    key = KEY,
    variants = DECLARED,
    defaultVariant = FLAG_DEFAULT,
    overrides = rules.override?.let { mapOf(KEY to it) } ?: emptyMap(),
    forcedVariants = rules.forced?.let { mapOf(KEY to it) } ?: emptyMap(),
    remoteConfig = remoteConfig(rules, "flags"),
    attributes = DeviceAttributes(platform = "ios"),
)

@RunWith(Parameterized::class)
class AssignmentOrderTest(private val name: String) {

    private val case = CASES.first { it.name == name }

    @Test
    fun `resolveExperiment follows the order of the rules`() {
        assertEquals(case.experiment, experiment(case.rules))
    }

    @Test
    fun `resolveFlag follows the order of the rules`() {
        assertEquals(case.flag, flag(case.rules))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun names(): List<Array<Any>> = CASES.map { arrayOf<Any>(it.name) }
    }
}

class AssignmentOrderExtraTest {

    @Test
    fun `an experiment override the build does not declare is held`() {
        assertEquals(r("A", DetourAssignmentSource.UNDECLARED), experiment(EVERY_LATER_RULE.copy(override = "E")))
    }

    @Test
    fun `a flag override the build does not declare is skipped`() {
        assertEquals(r("D", DetourAssignmentSource.REMOTE_WINNER), flag(EVERY_LATER_RULE.copy(override = "E")))
    }

    @Test
    fun `no remote rule`() {
        assertEquals(
            r("A", DetourAssignmentSource.DEFAULT),
            Assignment.resolveExperiment(deviceId = DEVICE_ID, key = KEY, variants = DECLARED),
        )
        assertEquals(
            r(FLAG_DEFAULT, DetourAssignmentSource.DEFAULT),
            Assignment.resolveFlag(deviceId = DEVICE_ID, key = KEY, variants = DECLARED, defaultVariant = FLAG_DEFAULT),
        )
    }

    @Test
    fun `the control is A when declared, else the first variant`() {
        assertEquals("A", Assignment.controlVariant(listOf("B", "A")))
        assertEquals("X", Assignment.controlVariant(listOf("X", "Y")))
        assertEquals("A", Assignment.controlVariant(emptyList()))
    }
}
