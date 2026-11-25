package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

// Gson's tree API only, so the module needs no ProGuard keep rules.
internal object Json {

    fun parse(text: String?): JsonElement? {
        if (text.isNullOrEmpty()) return null
        return try {
            JsonParser.parseString(text)
        } catch (_: Exception) {
            null
        }
    }

    fun isNumber(element: JsonElement?): Boolean = element is JsonPrimitive && element.isNumber

    fun isString(element: JsonElement?): Boolean = element is JsonPrimitive && element.isString

    fun isBoolean(element: JsonElement?): Boolean = element is JsonPrimitive && element.isBoolean

    fun string(element: JsonElement?): String? = if (isString(element)) element!!.asString else null

    fun double(element: JsonElement?): Double? = if (isNumber(element)) element!!.asDouble else null

    // A whole number is written without a fraction, as JavaScript writes it: 3, not 3.0.
    fun number(value: Double): JsonPrimitive =
        if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 9.007199254740992E15) {
            JsonPrimitive(value.toLong())
        } else {
            JsonPrimitive(value)
        }

    // Numbers become Double, as in JSON itself.
    fun toValue(element: JsonElement?): Any? = when {
        element == null || element.isJsonNull -> null
        element is JsonObject -> toMap(element)
        element is JsonArray -> element.map { toValue(it) }
        isBoolean(element) -> element.asBoolean
        isNumber(element) -> element.asDouble
        else -> element.asString
    }

    fun toMap(json: JsonObject): Map<String, Any?> =
        LinkedHashMap<String, Any?>().apply {
            for ((key, value) in json.entrySet()) put(key, toValue(value))
        }
}
