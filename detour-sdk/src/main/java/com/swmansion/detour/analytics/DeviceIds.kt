package com.swmansion.detour.analytics

import android.util.Log
import com.swmansion.detour.storage.DefaultStorageProvider
import com.swmansion.detour.storage.DetourStorage

/**
 * The one [DeviceIdProvider] of the process.
 *
 * Analytics and [com.swmansion.detour.Detour.getDeviceId] both read the id through it, so a first
 * launch never ends up with two different ids in memory. The storage of
 * [com.swmansion.detour.Detour.initialize] always wins: analytics must not move to another device
 * id because another module asked for the id first.
 */
internal object DeviceIds {

    private const val TAG = "Detour"

    private var provider: DeviceIdProvider? = null

    /** For `Detour.getDeviceId`. Before `Detour.initialize`, the first caller's storage is used. */
    @Synchronized
    fun provider(storage: DetourStorage): DeviceIdProvider =
        provider ?: DeviceIdProvider(storage).also { provider = it }

    /**
     * For `Detour.initialize`. Keeps a provider an earlier `getDeviceId` made only when it reads the
     * same store: an id it may still be generating is then the one analytics gets.
     */
    @Synchronized
    fun bindToInitialize(storage: DetourStorage): DeviceIdProvider {
        val current = provider
        if (current != null && isSameStore(current.storage, storage)) return current
        if (current != null) {
            Log.w(
                TAG,
                "[Detour:DEVICE_ID] Detour.getDeviceId() ran before Detour.initialize() with another storage. " +
                    "Analytics uses the storage of DetourConfig, so its device id may differ from the one " +
                    "read earlier. Call Detour.initialize() first, or pass the same storage to both.",
            )
        }
        return DeviceIdProvider(storage).also { provider = it }
    }

    // Every DefaultStorageProvider reads the same SharedPreferences file.
    private fun isSameStore(a: DetourStorage, b: DetourStorage): Boolean =
        a === b || (a is DefaultStorageProvider && b is DefaultStorageProvider)

    @Synchronized
    fun resetForTests() {
        provider = null
    }
}
