package com.swmansion.detour.identifiers

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Starts one identifier read. The result is null when the read does not run because the answer is
 * not known yet, and a failure when the read threw. Both, and a read still running at the limit,
 * are unknown, so the server keeps the value it has.
 */
internal fun <T> CoroutineScope.startRead(
    decision: ReadDecision,
    onFailure: (Throwable) -> Unit,
    read: () -> T?,
): Deferred<Result<T?>?> =
    async {
        when (decision) {
            ReadDecision.READ -> runCatching(read).onFailure(onFailure)
            ReadDecision.SKIP -> Result.success(null)
            ReadDecision.UNKNOWN -> null
        }
    }

internal suspend fun Deferred<Result<*>?>.isUnknown(): Boolean = !isCompleted || await()?.isSuccess != true

internal suspend fun <T> Deferred<Result<T?>?>.valueOrNull(): T? = if (isCompleted) await()?.getOrNull() else null
