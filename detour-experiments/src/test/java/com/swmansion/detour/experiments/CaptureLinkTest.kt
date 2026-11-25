package com.swmansion.detour.experiments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureLinkTest {

    @Test
    fun `reads every forced variant of the link`() {
        assertEquals(
            mapOf("promo" to "B", "darkMode" to "A"),
            CaptureLink.parseForcedVariants(
                "myapp://home?detour_experiments_force=promo%3AB&detour_experiments_force=darkMode:A",
            ),
        )
    }

    @Test
    fun `ignores a value that is not one capital letter`() {
        assertEquals(emptyMap<String, String>(), CaptureLink.parseForcedVariants("myapp://home?detour_experiments_force=promo:b"))
        assertEquals(emptyMap<String, String>(), CaptureLink.parseForcedVariants("myapp://home?detour_experiments_force=promo:AB"))
        assertEquals(emptyMap<String, String>(), CaptureLink.parseForcedVariants("myapp://home?detour_experiments_force=promo"))
    }

    @Test
    fun `a link with a malformed escape does not throw`() {
        assertEquals(emptyMap<String, String>(), CaptureLink.parseForcedVariants("myapp://home?foo=%E0%A4%A&bar=1"))
        assertEquals(emptyMap<String, String>(), CaptureLink.parseForcedVariants("myapp://home?%E0%A4%A=1"))
        assertEquals(
            mapOf("promo" to "B"),
            CaptureLink.parseForcedVariants(
                "myapp://home?detour_experiments_force=%E0%A4%A&detour_experiments_force=promo:B",
            ),
        )
    }

    @Test
    fun `decodes as decodeURIComponent does`() {
        assertEquals("a+b c", CaptureLink.decode("a+b%20c"))
        assertEquals("ą", CaptureLink.decode("%C4%85"))
        assertNull(CaptureLink.decode("%C4"))
        assertNull(CaptureLink.decode("%zz"))
        assertNull(CaptureLink.decode("%٣٣"))
    }
}
