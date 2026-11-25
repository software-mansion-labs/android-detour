package com.swmansion.detour.experiments

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AudienceTest {

    private fun attributes(json: JsonObject) = DeviceAttributes(
        platform = Json.string(json.get("platform")),
        osVersion = Json.string(json.get("osVersion")),
        locale = Json.string(json.get("locale")),
        appVersion = Json.string(json.get("appVersion")),
        channel = Json.string(json.get("channel")),
        runtimeVersion = Json.string(json.get("runtimeVersion")),
        isEmbedded = if (Json.isBoolean(json.get("isEmbedded"))) json.get("isEmbedded").asBoolean else null,
    )

    @Test
    fun `matches the audience vectors the dashboard tests`() {
        val vectors = Fixtures.array("audience-vectors.json")
        assertEquals(64, vectors.size)
        for (vector in vectors) {
            assertEquals(
                vector.get("name").asString,
                vector.get("matches").asBoolean,
                Audience.matches(vector.get("audience"), attributes(vector.getAsJsonObject("attributes"))),
            )
        }
    }

    @Test
    fun `an audience that is not a list matches no device`() {
        val ios = DeviceAttributes(platform = "ios")
        assertFalse(Audience.matches(JsonParser.parseString("""{"attribute":"platform"}"""), ios))
        assertFalse(Audience.matches(JsonParser.parseString("\"everyone\""), ios))
    }

    @Test
    fun `a condition with an unknown shape matches no device`() {
        val audience = JsonParser.parseString("""[{"attribute":"platform","is":"ios"}]""")
        assertFalse(Audience.matches(audience, DeviceAttributes(platform = "ios")))
    }

    @Test
    fun `compareVersions treats a missing part as 0`() {
        assertEquals(0, Audience.compareVersions("2.3", "2.3.0"))
        assertEquals(-1, Audience.compareVersions("2", "2.0.1"))
    }

    @Test
    fun `compareVersions compares parts as numbers, not as text`() {
        assertEquals(1, Audience.compareVersions("2.10", "2.9"))
    }

    @Test
    fun `compareVersions cannot compare a non-numeric part`() {
        assertNull(Audience.compareVersions("2.3-beta", "2.3"))
    }
}
