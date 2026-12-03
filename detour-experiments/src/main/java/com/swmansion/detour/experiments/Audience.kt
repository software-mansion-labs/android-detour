package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.math.BigInteger

// Both repos test `audience-vectors.json`: change the rules together.
internal object Audience {

    private val DIGITS = Regex("^\\d+$")
    private val LOCALE_SEPARATOR = Regex("[-_]")

    private class Condition(val attribute: String, val operator: String, val values: List<String>)

    fun matches(audience: JsonElement?, attributes: DeviceAttributes): Boolean {
        if (audience == null || audience.isJsonNull) return true
        if (audience !is JsonArray) return false
        return audience.all { element ->
            val condition = readCondition(element)
            condition != null && matchesCondition(condition, attributes)
        }
    }

    fun compareVersions(a: String, b: String): Int? {
        val x = versionParts(a) ?: return null
        val y = versionParts(b) ?: return null
        for (i in 0 until maxOf(x.size, y.size)) {
            val order = (x.getOrNull(i) ?: BigInteger.ZERO).compareTo(y.getOrNull(i) ?: BigInteger.ZERO)
            if (order != 0) return if (order < 0) -1 else 1
        }
        return 0
    }

    private fun isVersionAttribute(attribute: String) = attribute == "appVersion" || attribute == "osVersion"

    private fun versionParts(version: String): List<BigInteger>? {
        val parts = version.split(".")
        if (!parts.all { DIGITS.matches(it) }) return null
        return parts.map { BigInteger(it) }
    }

    private fun languageOf(locale: String): String = locale.split(LOCALE_SEPARATOR)[0].lowercase()

    private fun deviceValue(attribute: String, attributes: DeviceAttributes): String? {
        val value = when (attribute) {
            "platform" -> attributes.platform
            "appVersion" -> attributes.appVersion
            "osVersion" -> attributes.osVersion
            "locale" -> attributes.locale
            "channel" -> attributes.channel
            "runtimeVersion" -> attributes.runtimeVersion
            "bundle" -> attributes.isEmbedded?.let { if (it) "embedded" else "update" }
            else -> null
        }
        return value?.takeIf { it.isNotEmpty() }
    }

    private fun sameValue(attribute: String, device: String, value: String): Boolean = when {
        attribute == "locale" -> languageOf(device) == languageOf(value)
        isVersionAttribute(attribute) -> compareVersions(device, value) == 0
        else -> device == value
    }

    private fun readCondition(element: JsonElement): Condition? {
        if (element !is JsonObject) return null
        val attribute = Json.string(element.get("attribute")) ?: return null
        val operator = Json.string(element.get("operator")) ?: return null
        val values = element.get("values") as? JsonArray ?: return null
        if (!values.all { Json.isString(it) }) return null
        return Condition(attribute, operator, values.map { it.asString })
    }

    // A device with no value for the attribute, or a non-numeric version, fails `is_not` too.
    private fun matchesCondition(condition: Condition, attributes: DeviceAttributes): Boolean {
        val attribute = condition.attribute
        val values = condition.values
        val device = deviceValue(attribute, attributes) ?: return false
        if (values.isEmpty()) return false
        if (isVersionAttribute(attribute) && versionParts(device) == null) return false

        return when (condition.operator) {
            "is" -> values.any { sameValue(attribute, device, it) }
            "is_not" -> values.none { sameValue(attribute, device, it) }
            "at_least", "below" -> {
                if (!isVersionAttribute(attribute) || values.size != 1) return false
                val order = compareVersions(device, values[0]) ?: return false
                if (condition.operator == "at_least") order >= 0 else order < 0
            }
            else -> false
        }
    }
}
