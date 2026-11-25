package com.swmansion.detour.experiments

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

// The fixtures are byte-for-byte copies of the React Native SDK's `__tests__/fixtures`.
internal object Fixtures {
    fun array(name: String): List<JsonObject> {
        val text = javaClass.classLoader!!.getResource(name)!!.readText()
        return (JsonParser.parseString(text) as JsonArray).map { it as JsonObject }
    }

    fun json(text: String): JsonObject = JsonParser.parseString(text) as JsonObject

    fun config(text: String): DetourRemoteConfig = DetourRemoteConfig.parse(json(text))!!
}
