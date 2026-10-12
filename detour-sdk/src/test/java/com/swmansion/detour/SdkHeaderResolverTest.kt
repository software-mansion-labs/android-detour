package com.swmansion.detour

import org.junit.Assert.assertEquals
import org.junit.Test

object FirstTestMarker {
    @JvmField
    val SDK_HEADER_VALUE: String = "wrapper/9.9.9"
}

object SecondTestMarker {
    @JvmField
    val SDK_HEADER_VALUE: String = "flutter/9.9.9"
}

object BlankTestMarker {
    @JvmField
    val SDK_HEADER_VALUE: String = ""
}

object NonStringTestMarker {
    @JvmField
    val SDK_HEADER_VALUE: Int = 42
}

class SdkHeaderResolverTest {

    private val prefix = "com.swmansion.detour."
    private val fallback = "android/test"

    @Test
    fun `falls back to the native value when no marker exists`() {
        assertEquals(fallback, SdkHeaderResolver.resolve(listOf("${prefix}Missing"), fallback))
    }

    @Test
    fun `first existing marker wins`() {
        val names = listOf("${prefix}FirstTestMarker", "${prefix}SecondTestMarker")
        assertEquals("wrapper/9.9.9", SdkHeaderResolver.resolve(names, fallback))
    }

    @Test
    fun `missing marker is skipped in favour of the next one`() {
        val names = listOf("${prefix}Missing", "${prefix}SecondTestMarker")
        assertEquals("flutter/9.9.9", SdkHeaderResolver.resolve(names, fallback))
    }

    @Test
    fun `blank and non-string values are ignored`() {
        val names = listOf("${prefix}BlankTestMarker", "${prefix}NonStringTestMarker")
        assertEquals(fallback, SdkHeaderResolver.resolve(names, fallback))
    }

    @Test
    fun `generic marker is checked before the legacy Flutter marker`() {
        assertEquals(
            listOf(
                "com.swmansion.detour.DetourWrapperMarker",
                "com.swmansion.detour.DetourFlutterMarker",
            ),
            SdkHeaderResolver.MARKER_CLASS_NAMES,
        )
    }

    @Test
    fun `native apps report the android header`() {
        assertEquals(BuildConfig.SDK_HEADER_VALUE, SdkHeaderResolver.sdkHeaderValue)
    }
}
