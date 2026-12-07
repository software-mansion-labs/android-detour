// CONTRACT: Wrappers that bridge this SDK (such as the Flutter plugin)
// ship a marker class so requests carry the wrapper's own X-SDK value instead of
// "android/<version>". The class must be named exactly
// "com.swmansion.detour.DetourWrapperMarker" and expose a static String field
// "SDK_HEADER_VALUE", e.g. "flutter/1.2.0". consumer-rules.pro keeps it under R8.
//
// "com.swmansion.detour.DetourFlutterMarker" is still checked, so Flutter plugin
// releases that predate the generic marker keep reporting as Flutter.
// Counterpart: detour-flutter-plugin/android/src/main/kotlin/.../DetourFlutterMarker.kt

package com.swmansion.detour

internal object SdkHeaderResolver {
    internal val MARKER_CLASS_NAMES = listOf(
        "com.swmansion.detour.DetourWrapperMarker",
        "com.swmansion.detour.DetourFlutterMarker",
    )
    private const val HEADER_FIELD_NAME = "SDK_HEADER_VALUE"

    val sdkHeaderValue: String by lazy {
        resolve(MARKER_CLASS_NAMES, BuildConfig.SDK_HEADER_VALUE)
    }

    /**
     * Returns the value of the first marker class that exists and holds a
     * non-blank string, or [fallback] when none does (pure native apps).
     */
    internal fun resolve(markerClassNames: List<String>, fallback: String): String {
        for (className in markerClassNames) {
            val value = readMarker(className)
            if (!value.isNullOrBlank()) return value
        }
        return fallback
    }

    private fun readMarker(className: String): String? = try {
        val field = Class.forName(className).getDeclaredField(HEADER_FIELD_NAME)
        field.isAccessible = true
        field.get(null) as? String
    } catch (_: Throwable) {
        null
    }
}
