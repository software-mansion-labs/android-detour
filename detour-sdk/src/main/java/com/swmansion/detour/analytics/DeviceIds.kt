package com.swmansion.detour.analytics

import com.swmansion.detour.storage.DetourStorage

/**
 * The one [DeviceIdProvider] of the process.
 *
 * Analytics and [com.swmansion.detour.Detour.getDeviceId] both read the id through it, so a first
 * launch never ends up with two different ids in memory. The storage of the first caller is the
 * one the id is read from and written to; pass the same storage as `DetourConfig.storage`.
 */
internal object DeviceIds {

    @Volatile
    private var provider: DeviceIdProvider? = null

    @Synchronized
    fun provider(storage: DetourStorage): DeviceIdProvider =
        provider ?: DeviceIdProvider(storage).also { provider = it }

    @Synchronized
    fun resetForTests() {
        provider = null
    }
}
