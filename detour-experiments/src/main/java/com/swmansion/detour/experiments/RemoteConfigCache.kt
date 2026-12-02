package com.swmansion.detour.experiments

import com.swmansion.detour.storage.DetourStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

// The cached remote config of one App. Every method must run on the runtime's dispatcher.
internal class RemoteConfigCache(
    private val storage: DetourStorage?,
    appId: String,
) {
    val storageKey: String = storageKey(appId)

    private var memory: DetourRemoteConfig? = null
    private var clears = 0
    private var hydration: CompletableDeferred<Unit>? = null

    var fetchSettled = false
        private set

    var storageRead = storage == null
        private set

    fun read(): DetourRemoteConfig? = memory

    // Read once, in the caller's coroutine, so the launch decides the moment the read is done.
    // Later calls wait for the same read; a read that was cancelled runs again on the next call.
    suspend fun hydrate() {
        hydration?.let { return it.await() }
        val read = CompletableDeferred<Unit>()
        hydration = read
        try {
            readStored()
        } finally {
            if (!storageRead) hydration = null
            read.complete(Unit)
        }
    }

    private suspend fun readStored() {
        if (storage == null) return
        val clearsBefore = clears
        try {
            val stored = DetourRemoteConfig.parse(Json.parse(storage.getItem(storageKey)))
            if (clears == clearsBefore) apply(stored, persist = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unreadable storage: the fetch fills the cache instead.
        }
        storageRead = true
    }

    // A stored copy read late, or an older answer, must not replace a newer config.
    suspend fun apply(incoming: DetourRemoteConfig?, persist: Boolean = true): Boolean {
        if (incoming == null) return false
        val current = memory
        if (current != null && incoming.version <= current.version) return false
        memory = incoming
        if (persist && storage != null) {
            try {
                storage.setItem(storageKey, incoming.raw.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Quota or a broken storage: the config stays in memory.
            }
        }
        return true
    }

    // Returns whether a config was cached. Clears the stored copy even when memory held none.
    suspend fun clear(): Boolean {
        clears += 1
        val hadConfig = memory != null
        memory = null
        if (storage != null) EventOutbox.removeStored(storage, storageKey, "")
        return hadConfig
    }

    fun markFetchSettled() {
        fetchSettled = true
    }

    companion object {
        private const val PREFIX = "detour-experiments:remote_config"

        fun storageKey(appId: String): String = if (appId.isNotEmpty()) "$PREFIX:$appId" else PREFIX
    }
}
