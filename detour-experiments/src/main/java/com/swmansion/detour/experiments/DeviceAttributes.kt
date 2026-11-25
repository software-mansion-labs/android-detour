package com.swmansion.detour.experiments

import android.content.Context
import android.os.Build
import java.util.Locale

// What audience rules match against. Natively only the first four are known; the Expo ones stay
// empty, so a condition on them matches no device, as it does in a React Native app without Expo.
internal data class DeviceAttributes(
    val platform: String? = null,
    val osVersion: String? = null,
    val locale: String? = null,
    val appVersion: String? = null,
    val channel: String? = null,
    val runtimeVersion: String? = null,
    val isEmbedded: Boolean? = null,
) {
    // Sent with every exposure, as the dashboard segments by them.
    fun sentFields(): Map<String, String> = buildMap {
        platform?.let { put("platform", it) }
        osVersion?.let { put("osVersion", it) }
        locale?.let { put("locale", it) }
        appVersion?.let { put("appVersion", it) }
        channel?.let { put("channel", it) }
        runtimeVersion?.let { put("runtimeVersion", it) }
    }

    companion object {
        // The dashboard refuses an exposure whose version or locale is longer.
        const val MAX_LENGTH = 64

        fun sendable(value: String?): String? =
            if (!value.isNullOrEmpty() && value.length <= MAX_LENGTH) value else null

        fun read(context: Context, appVersion: String?): DeviceAttributes =
            DeviceAttributes(
                platform = "android",
                // The release number ("14"), which audience rules use, not the API level.
                osVersion = sendable(Build.VERSION.RELEASE) ?: Build.VERSION.SDK_INT.toString(),
                locale = sendable(runCatching { Locale.getDefault().toLanguageTag() }.getOrNull()),
                appVersion = sendable(appVersion) ?: sendable(readVersionName(context)),
            )

        @Suppress("DEPRECATION")
        private fun readVersionName(context: Context): String? = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()
    }
}
