package com.swmansion.detour.identifiers

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentifierReadTest {

    @Test
    fun `a read value is known, and so is a skipped one`() = runTest {
        val read = startRead(ReadDecision.READ, {}) { "id-1" }.also { it.await() }
        assertFalse(read.isUnknown())
        assertEquals("id-1", read.valueOrNull())

        val skipped = startRead<String>(ReadDecision.SKIP, {}) { error("not read") }.also { it.await() }
        assertFalse(skipped.isUnknown())
        assertNull(skipped.valueOrNull())
    }

    @Test
    fun `a failed read, one not known yet and one still running are unknown`() = runTest {
        val failed = startRead<String>(ReadDecision.READ, {}) { error("Play services") }.also { it.await() }
        val notKnown = startRead<String>(ReadDecision.UNKNOWN, {}) { "id-1" }.also { it.await() }
        val running = backgroundScope.startRead(ReadDecision.READ, {}) { runBlocking { delay(10_000) }; "id-1" }

        for (deferred in listOf(failed, notKnown, running)) {
            assertTrue(deferred.isUnknown())
            assertNull(deferred.valueOrNull())
        }
    }
}
