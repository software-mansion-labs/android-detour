package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

internal class RemoteRule(
    val enabled: Boolean,
    val rolloutPercent: Double,
    val variants: List<String>,
    val variantWeights: Map<String, Double>?,
    val winner: String?,
    val payloads: JsonObject?,
    // Not validated here. `Audience.matches` rejects an audience it cannot read, so one bad
    // audience does not drop the other rules.
    val audience: JsonElement?,
) {
    fun payload(variant: String): JsonObject? = payloads?.get(variant) as? JsonObject
}

/** The remote config of the App, as the Detour dashboard publishes it. */
class DetourRemoteConfig internal constructor(
    val version: Double,
    val updatedAt: String?,
    internal val experiments: Map<String, RemoteRule>,
    internal val flags: Map<String, RemoteRule>,
    // The payload as received, with only the rules that could be read. Stored as the cache.
    internal val raw: JsonObject,
) {
    /** The keys of the experiments it has a rule for. */
    val experimentKeys: Set<String> get() = experiments.keys

    /** The keys of the flags it has a rule for. */
    val flagKeys: Set<String> get() = flags.keys

    override fun equals(other: Any?): Boolean = other is DetourRemoteConfig && other.raw == raw

    override fun hashCode(): Int = raw.hashCode()

    override fun toString(): String = "DetourRemoteConfig(version=$version, updatedAt=$updatedAt)"

    internal companion object {

        fun parse(value: JsonElement?): DetourRemoteConfig? {
            if (value !is JsonObject) return null
            val version = Json.double(value.get("version")) ?: return null
            val experiments = readRules(value.get("experiments")) ?: return null
            val flags = readRules(value.get("flags")) ?: return null

            val raw = value.deepCopy()
            raw.add("experiments", experiments.second)
            raw.add("flags", flags.second)
            return DetourRemoteConfig(
                version = version,
                updatedAt = Json.string(value.get("updatedAt")),
                experiments = experiments.first,
                flags = flags.first,
                raw = raw,
            )
        }

        // A rule that cannot be read is left out, so one bad rule does not block every other rule.
        // Its experiment or flag then stays on control, as if it had no rule.
        private fun readRules(value: JsonElement?): Pair<Map<String, RemoteRule>, JsonObject>? {
            if (value !is JsonObject) return null
            val rules = LinkedHashMap<String, RemoteRule>()
            val raw = JsonObject()
            for ((key, element) in value.entrySet()) {
                val rule = readRule(element) ?: continue
                rules[key] = rule
                raw.add(key, element)
            }
            return rules to raw
        }

        private fun readRule(value: JsonElement?): RemoteRule? {
            if (value !is JsonObject) return null
            val enabled = value.get("enabled")
            val rolloutPercent = Json.double(value.get("rolloutPercent"))
            val variants = value.get("variants") as? JsonArray
            val weights = value.get("variantWeights")
            val winner = value.get("winner")

            if (!Json.isBoolean(enabled)) return null
            if (rolloutPercent == null || !rolloutPercent.isFinite()) return null
            if (variants == null || variants.size() == 0 || !variants.all { Json.isString(it) }) return null
            if (value.has("variantWeights") && weights !is JsonObject) return null
            // The field must be there: `null` when the experiment has no winner.
            if (winner == null || !(winner.isJsonNull || Json.isString(winner))) return null

            return RemoteRule(
                enabled = enabled!!.asBoolean,
                rolloutPercent = rolloutPercent,
                variants = variants.map { it.asString },
                variantWeights = (weights as? JsonObject)?.let { readWeights(it) },
                winner = Json.string(winner),
                payloads = value.get("payloads") as? JsonObject,
                audience = value.get("audience"),
            )
        }

        private fun readWeights(weights: JsonObject): Map<String, Double> =
            LinkedHashMap<String, Double>().apply {
                for ((variant, weight) in weights.entrySet()) Json.double(weight)?.let { put(variant, it) }
            }
    }
}
