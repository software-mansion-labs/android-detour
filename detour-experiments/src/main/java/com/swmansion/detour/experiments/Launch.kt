package com.swmansion.detour.experiments

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Waits for what a session needs, within its time budgets, then takes the session. Runs on the
// runtime's dispatcher. Cancelling it stops the waits, not the fetch or the cache read it started.
internal class Launch(
    private val cache: RemoteConfigCache,
    private val fetcher: RemoteConfigFetcher,
    private val deviceId: suspend () -> String,
    private val attributes: () -> DeviceAttributes,
    firstLaunchTimeoutMs: Long,
    refreshTimeoutMs: Long,
) {
    private val firstLaunchMs = SessionTiming.budgetMs(firstLaunchTimeoutMs)
    private val refreshMs = SessionTiming.budgetMs(refreshTimeoutMs)

    suspend fun awaitSession(): Session = coroutineScope {
        var id: String? = null
        val state = MutableStateFlow(
            SessionReadiness(
                configRead = cache.storageRead,
                hasConfig = cache.read() != null,
                fetchSettled = cache.fetchSettled,
                firstLaunchBudgetElapsed = firstLaunchMs <= 0,
                refreshBudgetElapsed = refreshMs <= 0,
            ),
        )
        fun update(change: (SessionReadiness) -> SessionReadiness) =
            state.update { change(it).copy(hasConfig = cache.read() != null) }

        launch {
            cache.hydrate()
            update { it.copy(configRead = true) }
        }
        if (!cache.fetchSettled) {
            launch {
                fetcher.refresh()
                update { it.copy(fetchSettled = true) }
            }
        }
        launch {
            // An id that cannot be read leaves the device undecided: every rule gives its default.
            id = try {
                deviceId()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            update { it.copy(deviceIdRead = true) }
        }
        launch {
            delay(SessionTiming.STORAGE_DEADLINE_MS)
            update { it.copy(storageDeadlineElapsed = true) }
        }
        if (firstLaunchMs > 0) {
            launch {
                delay(firstLaunchMs)
                update { it.copy(firstLaunchBudgetElapsed = true) }
            }
        }
        if (refreshMs > 0) {
            launch {
                delay(refreshMs)
                update { it.copy(refreshBudgetElapsed = true) }
            }
        }

        state.first { SessionTiming.isReady(it) }
        coroutineContext.cancelChildren()
        Session(deviceId = id, remoteConfig = cache.read(), attributes = attributes())
    }
}
