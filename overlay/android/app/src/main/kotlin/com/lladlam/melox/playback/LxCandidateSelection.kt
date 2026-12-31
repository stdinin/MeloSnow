package com.lladlam.melox.playback

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal class LxResolutionTimeoutException : IOException("音源解析超时")

internal fun hasLxResolutionTimeout(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(8).any { it is LxResolutionTimeoutException }

/** Give the preferred script a head start, then let at most two distinct scripts compete. */
internal fun <T : Any> firstLxCandidate(
    count: Int,
    remainingMs: () -> Long,
    headStartMs: Long = 1_200L,
    resolve: (Int) -> T?,
): T? = runBlocking {
    var index = 0
    while (index < count) {
        val budget = remainingMs()
        if (budget <= 0L) break
        val primaryIndex = index++
        val primary = async { runInterruptible(Dispatchers.IO) { resolve(primaryIndex) } }
        val completed = withTimeoutOrNull(minOf(headStartMs, budget)) { primary.join(); true } == true
        val remaining = remainingMs()
        if (completed || index == count || remaining <= 0L) {
            val result = withTimeoutOrNull(remaining) { primary.await() }
            primary.cancel()
            if (result != null) return@runBlocking result
            continue
        }

        val backupIndex = index++
        val backup = async { runInterruptible(Dispatchers.IO) { resolve(backupIndex) } }
        val result = try {
            withTimeoutOrNull(remaining) {
                select<T?> {
                    primary.onAwait { it ?: backup.await() }
                    backup.onAwait { it ?: primary.await() }
                }
            }
        } finally {
            primary.cancel()
            backup.cancel()
        }
        if (result != null) return@runBlocking result
    }
    null
}
