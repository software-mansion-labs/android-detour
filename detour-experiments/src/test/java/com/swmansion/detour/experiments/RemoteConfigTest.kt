package com.swmansion.detour.experiments

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteConfigTest {

    private val rule = """{"status":"running","enabled":true,"rolloutPercent":50,"variants":["A","B"],"winner":null}"""

    private fun parse(text: String) = DetourRemoteConfig.parse(JsonParser.parseString(text))

    @Test
    fun `keeps a well-formed payload as it is`() {
        val text = """{"version":3,"updatedAt":"2026-11-10T00:00:00.000Z","experiments":{"promo":$rule},""" +
            """"flags":{"darkMode":{"status":"running","enabled":true,"rolloutPercent":50,"variants":["A","B"],"winner":null,"variantWeights":{"A":0,"B":1}}}}"""
        val parsed = parse(text)!!
        assertEquals(JsonParser.parseString(text), parsed.raw)
        assertEquals(3.0, parsed.version, 0.0)
        assertEquals("2026-11-10T00:00:00.000Z", parsed.updatedAt)
        assertEquals(mapOf("A" to 0.0, "B" to 1.0), parsed.flags["darkMode"]!!.variantWeights)
    }

    @Test
    fun `leaves out a rule it cannot read and keeps the others`() {
        val parsed = parse(
            """{"version":4,"updatedAt":"2026-11-10T00:00:00.000Z","experiments":{
                "promo":$rule,
                "noVariants":{"status":"running","enabled":true,"rolloutPercent":50,"variants":[],"winner":null},
                "noWinnerField":{"status":"running","enabled":true,"rolloutPercent":50,"variants":["A"]},
                "nullWeights":{"status":"running","enabled":true,"rolloutPercent":50,"variants":["A"],"winner":null,"variantWeights":null},
                "notAnObject":"running"},
              "flags":{"darkMode":$rule,
                "badRollout":{"status":"running","enabled":true,"rolloutPercent":"50","variants":["A","B"],"winner":null}}}""",
        )!!
        assertEquals(setOf("promo"), parsed.experimentKeys)
        assertEquals(setOf("darkMode"), parsed.flagKeys)
        assertEquals(4.0, parsed.version, 0.0)
        assertEquals(setOf("promo"), parsed.raw.getAsJsonObject("experiments").keySet())
    }

    @Test
    fun `rejects a payload with no version or no rule maps`() {
        assertNull(parse("null"))
        assertNull(parse("[]"))
        assertNull(parse("""{"experiments":{},"flags":{}}"""))
        assertNull(parse("""{"version":"1","experiments":{},"flags":{}}"""))
        assertNull(parse("""{"version":1,"experiments":{}}"""))
        assertNull(parse("""{"version":1,"experiments":[],"flags":{}}"""))
    }
}
