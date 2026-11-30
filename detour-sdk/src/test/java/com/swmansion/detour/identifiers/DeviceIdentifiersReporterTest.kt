package com.swmansion.detour.identifiers

import com.google.gson.JsonObject
import com.swmansion.detour.api.HttpClient
import com.google.android.gms.appset.AppSetIdInfo
import com.swmansion.detour.consent.GateDecision
import com.swmansion.detour.consent.SdkConfig
import com.swmansion.detour.models.AdvertisingId
import com.swmansion.detour.models.AppSetId
import com.swmansion.detour.models.DirectMatchRequest
import com.swmansion.detour.test.InMemoryStorage
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentifiersReporterTest {

    private val aaid = AdvertisingId("38400000-8cf0-11bd-b23e-10b96e40000d")

    @Test
    fun `only changed fields go out and a gone value is cleared`() {
        val first = DeviceIdentifiersReporter.changes(DeviceIdentifiers(aaid).encodedFields(), emptySet(), emptyMap())
        assertEquals(aaid.id, first.first.getAsJsonObject("advertising_id")["id"].asString)
        assertEquals("aaid", first.first.getAsJsonObject("advertising_id")["type"].asString)

        val unchanged = DeviceIdentifiersReporter.changes(DeviceIdentifiers(aaid).encodedFields(), emptySet(), first.second)
        assertEquals(0, unchanged.first.size())

        val withdrawn = DeviceIdentifiersReporter.changes(emptyMap(), emptySet(), first.second)
        assertTrue(withdrawn.first["advertising_id"].isJsonNull)
        assertTrue(withdrawn.second.isEmpty())

        val notKnown = DeviceIdentifiersReporter.changes(emptyMap(), setOf("advertising_id"), first.second)
        assertEquals(0, notKnown.first.size())
        assertEquals(first.second, notKnown.second)
    }

    @Test
    fun `an identifier is read with consent and the flag, and is unknown while either is not known`() {
        val flagOn = SdkConfig(1, emptyMap(), mapOf("read_advertising_id" to true))
        val flagOff = SdkConfig(1, emptyMap())
        assertEquals(ReadDecision.READ, readDecision("read_advertising_id", GateDecision.SEND, flagOn))
        assertEquals(ReadDecision.SKIP, readDecision("read_advertising_id", GateDecision.SEND, flagOff))
        assertEquals(ReadDecision.SKIP, readDecision("read_advertising_id", GateDecision.DROP, flagOn))
        assertEquals(ReadDecision.UNKNOWN, readDecision("read_advertising_id", GateDecision.WAIT, flagOn))
        assertEquals(ReadDecision.UNKNOWN, readDecision("read_advertising_id", GateDecision.SEND, null))
    }

    @Test
    fun `a failed send is tried again in the foreground and stops once answered`() = runTest {
        val answers = mutableListOf(false, true)
        var sendCount = 0
        val reporter = DeviceIdentifiersReporter(
            InMemoryStorage(),
            canSend = { true },
            current = { DeviceIdentifiers(aaid) },
            deviceId = { "device" },
            send = { sendCount++; answers.removeFirstOrNull() ?: true },
            scope = backgroundScope,
            isInForeground = { true },
        )

        reporter.sync()
        assertEquals(1, sendCount)
        advanceTimeBy(2_001)
        assertEquals(2, sendCount)
        advanceTimeBy(200_000)
        assertEquals(2, sendCount)
    }

    @Test
    fun `no retry in the background or after the app left the foreground`() = runTest {
        var isInForeground = false
        var sendCount = 0
        val reporter = DeviceIdentifiersReporter(
            InMemoryStorage(),
            canSend = { true },
            current = { DeviceIdentifiers(aaid) },
            deviceId = { "device" },
            send = { sendCount++; false },
            scope = backgroundScope,
            isInForeground = { isInForeground },
        )

        reporter.sync()
        advanceTimeBy(200_000)
        assertEquals(1, sendCount)

        isInForeground = true
        reporter.sync()
        reporter.stopRetries()
        advanceTimeBy(200_000)
        assertEquals(2, sendCount)
    }

    @Test
    fun `an answered state is not sent again but a failed one is`() = runTest {
        val bodies = mutableListOf<JsonObject>()
        var answer = false
        val reporter = DeviceIdentifiersReporter(
            InMemoryStorage(),
            canSend = { true },
            current = { DeviceIdentifiers(aaid) },
            deviceId = { "3f2b8c1e-9d4a-4c55-8f0e-2a6b7c8d9e01" },
            send = { bodies += it; answer },
            scope = backgroundScope,
            isInForeground = { false },
        )

        reporter.sync()
        reporter.sync()
        assertEquals(2, bodies.size)
        assertEquals("3f2b8c1e-9d4a-4c55-8f0e-2a6b7c8d9e01", bodies.first()["device_id"].asString)

        answer = true
        reporter.sync()
        reporter.sync()
        assertEquals(3, bodies.size)
    }

    @Test
    fun `what the first match carried is not sent again`() = runTest {
        val bodies = mutableListOf<JsonObject>()
        var current = DeviceIdentifiers(aaid)
        val reporter = DeviceIdentifiersReporter(
            InMemoryStorage(),
            canSend = { true },
            current = { current },
            deviceId = { "device" },
            send = { bodies += it; true },
            scope = backgroundScope,
            isInForeground = { false },
        )

        reporter.markSent(current, "device")
        reporter.sync()
        assertTrue(bodies.isEmpty())

        current = DeviceIdentifiers.NONE
        reporter.sync()
        assertTrue(bodies.single()["advertising_id"].isJsonNull)
    }

    @Test
    fun `identifiers go only after the first match and as mmp`() {
        assertTrue(DeviceIdentifiersReporter.canSend(isStarted = true, isMatchInFlight = false, isFirstLaunch = false, sdkPackage = "mmp"))
        assertTrue(!DeviceIdentifiersReporter.canSend(isStarted = false, isMatchInFlight = false, isFirstLaunch = false, sdkPackage = "mmp"))
        assertTrue(!DeviceIdentifiersReporter.canSend(isStarted = true, isMatchInFlight = true, isFirstLaunch = false, sdkPackage = "mmp"))
        assertTrue(!DeviceIdentifiersReporter.canSend(isStarted = true, isMatchInFlight = false, isFirstLaunch = true, sdkPackage = "mmp"))
        assertTrue(!DeviceIdentifiersReporter.canSend(isStarted = true, isMatchInFlight = false, isFirstLaunch = false, sdkPackage = "core"))
    }

    @Test
    fun `nothing goes out before the reporter may send`() = runTest {
        val bodies = mutableListOf<JsonObject>()
        DeviceIdentifiersReporter(
            InMemoryStorage(),
            canSend = { false },
            current = { DeviceIdentifiers(aaid) },
            deviceId = { "device" },
            send = { bodies += it; true },
            scope = backgroundScope,
            isInForeground = { false },
        ).sync()

        assertTrue(bodies.isEmpty())
    }

    @Test
    fun `a zero or blank advertising ID is no ID, and it goes lowercase`() {
        assertNull(AdvertisingIdReader.normalized("00000000-0000-0000-0000-000000000000"))
        assertNull(AdvertisingIdReader.normalized(""))
        assertEquals(aaid.id, AdvertisingIdReader.normalized(aaid.id.uppercase()))
    }

    @Test
    fun `the match request carries the advertising ID only when set`() {
        val without = HttpClient.gson.toJsonTree(DirectMatchRequest("c_1")).asJsonObject
        assertTrue(!without.has("advertising_id"))

        val with = HttpClient.gson.toJsonTree(DirectMatchRequest("c_1", advertisingId = aaid)).asJsonObject
        assertEquals(aaid.id, with.getAsJsonObject("advertising_id")["id"].asString)
    }

    @Test
    fun `the App Set ID goes with its scope`() {
        val appSetId = AppSetId("9b4c1f0e-2d3a-4e5f-8a7b-6c5d4e3f2a1b", AppSetIdReader.scopeName(AppSetIdInfo.SCOPE_DEVELOPER))
        val fields = DeviceIdentifiersReporter.changes(DeviceIdentifiers(appSetId = appSetId).encodedFields(), emptySet(), emptyMap()).first
        assertEquals("developer", fields.getAsJsonObject("app_set_id")["scope"].asString)
        assertEquals("app", AppSetIdReader.scopeName(AppSetIdInfo.SCOPE_APP))

        val match = HttpClient.gson.toJsonTree(DirectMatchRequest("c_1", appSetId = appSetId)).asJsonObject
        assertEquals(appSetId.id, match.getAsJsonObject("app_set_id")["id"].asString)
    }

    @Test
    fun `feature flags are read and a missing or odd one is off`() {
        val config = SdkConfig.fromJson("""{"schema_version":1,"consent_gate_default":{},"feature_flags":{"read_app_set_id":true,"other":"yes"}}""")!!
        assertTrue(config.isOn("read_app_set_id"))
        assertTrue(!config.isOn("other"))
        assertTrue(!SdkConfig.fromJson("""{"schema_version":1,"consent_gate_default":{}}""")!!.isOn("read_app_set_id"))
    }
}
