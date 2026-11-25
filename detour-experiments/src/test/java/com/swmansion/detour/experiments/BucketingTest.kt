package com.swmansion.detour.experiments

import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BucketingTest {

    private val deviceIds = (0 until 400).map { "00000000-0000-4000-8000-${it.toString().padStart(12, '0')}" }

    @Test
    fun `murmurhash3 matches the reference values of MurmurHash3 x86 32-bit`() {
        assertEquals(0L, MurmurHash3.hash("", 0))
        assertEquals(0x514e28b7L, MurmurHash3.hash("", 1))
        assertEquals(0x248bfa47L, MurmurHash3.hash("hello", 0))
        assertEquals(0x2e4ff723L, MurmurHash3.hash("The quick brown fox jumps over the lazy dog", 0))
    }

    @Test
    fun `hashes the low byte of each UTF-16 code unit, as the other SDKs do`() {
        // "ą" is U+0105, so it hashes as the byte 0x05, not as its two UTF-8 bytes.
        assertEquals(MurmurHash3.hash("\u0005"), MurmurHash3.hash("ą"))
        assertEquals(MurmurHash3.hash("promo\u0005"), MurmurHash3.hash("promoą"))
    }

    @Test
    fun `the promo golden values match the React Native SDK`() {
        val id = "00000000-0000-4000-8000-000000000000"
        assertEquals(60, Bucketing.bucket(id, "promo"))
        assertEquals(42, Bucketing.enrollmentBucket(id, "promo"))
    }

    @Test
    fun `gives one device the same buckets on every call`() {
        for (id in deviceIds.take(20)) {
            assertEquals(Bucketing.bucket(id, "promo"), Bucketing.bucket(id, "promo"))
            assertEquals(Bucketing.enrollmentBucket(id, "promo"), Bucketing.enrollmentBucket(id, "promo"))
        }
    }

    @Test
    fun `keeps every bucket in 0 to 99 and reaches most of them`() {
        val seen = deviceIds.map { Bucketing.bucket(it, "promo") }.onEach { assertTrue(it in 0..99) }.toSet()
        assertTrue(seen.size > 90)
    }

    @Test
    fun `splits the buckets as the dashboard does`() {
        for (vector in Fixtures.array("bucket-vectors.json")) {
            val kind = if (vector.get("kind").asString == "flag") RuleKind.FLAG else RuleKind.EXPERIMENT
            val variants = vector.getAsJsonArray("variants").map { it.asString }
            val weights = (vector.get("variantWeights") as? JsonObject)
                ?.entrySet()?.associate { (variant, weight) -> variant to weight.asDouble }
            val arms = (0 until 100).joinToString("") { Assignment.bucketVariant(it, variants, weights, kind) }
            assertEquals(vector.get("name").asString, vector.get("arms").asString, arms)
        }
    }

    @Test
    fun `enrolls the buckets the dashboard counts`() {
        for (vector in Fixtures.array("bucket-vectors.json")) {
            val enrolled = vector.get("enrolled").asString
            val rollout = vector.get("rolloutPercent").asDouble
            assertEquals(100, enrolled.length)
            for (id in deviceIds) {
                val bucket = Bucketing.enrollmentBucket(id, "promo")
                assertEquals(vector.get("name").asString, enrolled[bucket] == '1', Assignment.isEnrolled(id, "promo", rollout))
            }
        }
    }

    @Test
    fun `raising the rollout keeps every enrolled device enrolled`() {
        for (id in deviceIds) {
            if (Assignment.isEnrolled(id, "promo", 10.0)) assertTrue(Assignment.isEnrolled(id, "promo", 50.0))
        }
    }
}
