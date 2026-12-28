package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Per-source cache / singleflight key scoped to query, page, pageSize, and provider registry generation. */
internal data class LxSearchSourceKey(
    val type: LxUnifiedSearchType,
    val sourceId: SourceId,
    val normalizedQuery: String,
    val page: Int,
    val pageSize: Int,
    val registryGeneration: Long,
)

/** Snapshot of search engine efficiency metrics for telemetry and performance tests. */
data class LxSearchMetricsSnapshot(
    val networkRequests: Long,
    val cacheHits: Long,
    val cacheMisses: Long,
    val coalescedRequests: Long,
    val retries: Long,
    val timeouts: Long,
    val progressiveEmissions: Long,
) {
    val totalLookups: Long get() = cacheHits + cacheMisses
    val cacheHitRate: Double get() = if (totalLookups == 0L) 0.0 else cacheHits.toDouble() / totalLookups.toDouble()
}

internal class LxSearchMetricsCollector {
    private val networkRequests = AtomicLong(0L)
    private val cacheHits = AtomicLong(0L)
    private val cacheMisses = AtomicLong(0L)
    private val coalescedRequests = AtomicLong(0L)
    private val retries = AtomicLong(0L)
    private val timeouts = AtomicLong(0L)
    private val progressiveEmissions = AtomicLong(0L)

    fun recordNetworkRequest() { networkRequests.incrementAndGet() }
    fun recordCacheHit() { cacheHits.incrementAndGet() }
    fun recordCacheMiss() { cacheMisses.incrementAndGet() }
    fun recordCoalesced() { coalescedRequests.incrementAndGet() }
    fun recordRetry() { retries.incrementAndGet() }
    fun recordTimeout() { timeouts.incrementAndGet() }
    fun recordProgressiveEmission() { progressiveEmissions.incrementAndGet() }

    fun snapshot(): LxSearchMetricsSnapshot = LxSearchMetricsSnapshot(
        networkRequests = networkRequests.get(),
        cacheHits = cacheHits.get(),
        cacheMisses = cacheMisses.get(),
        coalescedRequests = coalescedRequests.get(),
        retries = retries.get(),
        timeouts = timeouts.get(),
        progressiveEmissions = progressiveEmissions.get(),
    )

    fun reset() {
        networkRequests.set(0L)
        cacheHits.set(0L)
        cacheMisses.set(0L)
        coalescedRequests.set(0L)
        retries.set(0L)
        timeouts.set(0L)
        progressiveEmissions.set(0L)
    }
}

/**
 * Bounded per-source LRU + TTL cache for public catalog search pages.
 *
 * Safety invariants:
 * - Never caches empty pages, failures, timeouts, or overly long queries (> 256 chars).
 * - Automatically isolated by [LxSearchSourceKey.registryGeneration] so source/plugin changes
 *   never serve stale entries.
 * - Per-source granularity means retrying a partial failure hits cache for already-succeeded
 *   platforms and only re-fetches the failed platform(s).
 */
internal class LxSearchResultCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    ttlMs: Long = DEFAULT_TTL_MS,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private data class Entry(
        val createdNanos: Long,
        val page: MusicPage<*>,
    )

    private val ttlNanos = TimeUnit.MILLISECONDS.toNanos(ttlMs.coerceAtLeast(0L))
    private val entries = LinkedHashMap<LxSearchSourceKey, Entry>(64, 0.75f, true)

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: LxSearchSourceKey): MusicPage<T>? {
        if (ttlNanos <= 0L || maxEntries <= 0 || key.normalizedQuery.length > MAX_CACHED_QUERY_LENGTH) {
            return null
        }
        synchronized(entries) {
            val cached = entries[key] ?: return null
            val age = nanoTime() - cached.createdNanos
            if (age in 0L until ttlNanos) {
                return cached.page as MusicPage<T>
            }
            entries.remove(key)
            return null
        }
    }

    fun put(key: LxSearchSourceKey, page: MusicPage<*>) {
        if (ttlNanos <= 0L || maxEntries <= 0) return
        if (key.normalizedQuery.isBlank() || key.normalizedQuery.length > MAX_CACHED_QUERY_LENGTH) return
        // Never cache empty pages (transient soft-empty responses such as Kugou burst rate-limits
        // must remain immediately retryable).
        if (page.items.isEmpty()) return
        synchronized(entries) {
            entries[key] = Entry(nanoTime(), page)
            while (entries.size > maxEntries) {
                val eldest = entries.entries.firstOrNull()?.key ?: break
                entries.remove(eldest)
            }
        }
    }

    fun clear() {
        synchronized(entries) { entries.clear() }
    }

    fun size(): Int = synchronized(entries) { entries.size }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256
        const val DEFAULT_TTL_MS = 60_000L
        private const val MAX_CACHED_QUERY_LENGTH = 256
    }
}

/**
 * Cancellation-safe singleflight coalescer.
 *
 * Concurrent callers requesting the identical key share a single upstream execution.
 * - If one waiter cancels while another waiter is still active, the upstream call continues.
 * - If ALL waiters cancel, the shared upstream coroutine is cancelled immediately, propagating
 *   cancellation down to OkHttp `call.cancel()`.
 */
internal class LxInFlightCoalescer<K : Any> {
    private class Flight<V>(
        val deferred: CompletableDeferred<V>,
        val job: Job,
    ) {
        val waiters = AtomicInteger(1)
    }

    private val lock = Any()
    private val inFlight = HashMap<K, Flight<*>>()
    private val runnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Suppress("UNCHECKED_CAST")
    suspend fun <V> run(
        key: K,
        onCoalesced: () -> Unit = {},
        block: suspend () -> V,
    ): V {
        var joined = false
        val flight: Flight<V> = synchronized(lock) {
            val existing = inFlight[key] as? Flight<V>
            if (existing != null && !existing.deferred.isCompleted && existing.waiters.get() > 0) {
                existing.waiters.incrementAndGet()
                joined = true
                existing
            } else {
                val deferred = CompletableDeferred<V>()
                lateinit var created: Flight<V>
                val job = runnerScope.launch {
                    try {
                        val value = block()
                        synchronized(lock) {
                            if (inFlight[key] === created) inFlight.remove(key)
                        }
                        deferred.complete(value)
                    } catch (cancelled: CancellationException) {
                        synchronized(lock) {
                            if (inFlight[key] === created) inFlight.remove(key)
                        }
                        deferred.cancel(cancelled)
                        throw cancelled
                    } catch (error: Throwable) {
                        synchronized(lock) {
                            if (inFlight[key] === created) inFlight.remove(key)
                        }
                        deferred.completeExceptionally(error)
                    }
                }
                created = Flight(deferred, job)
                inFlight[key] = created
                created
            }
        }
        if (joined) onCoalesced()
        return try {
            flight.deferred.await()
        } catch (cancelled: CancellationException) {
            val shouldCancel = synchronized(lock) {
                val remaining = flight.waiters.decrementAndGet()
                if (remaining <= 0) {
                    if (inFlight[key] === flight) inFlight.remove(key)
                    true
                } else {
                    false
                }
            }
            if (shouldCancel) {
                flight.job.cancel(cancelled)
            }
            throw cancelled
        }
    }
}

/** Normalized error category for search retry decisions and user-facing diagnostics. */
internal enum class LxSearchErrorKind {
    Timeout,
    RateLimited,
    Network,
    Unsupported,
    ServiceError,
}

internal object LxSearchRetryPolicy {
    fun classify(error: Throwable): LxSearchErrorKind {
        if (error is LxSearchTimeoutException || error is SocketTimeoutException) return LxSearchErrorKind.Timeout
        val msg = error.message.orEmpty().lowercase(Locale.ROOT)
        return when {
            msg.contains("当前不可用") || msg.contains("没有") || msg.contains("不支持") -> LxSearchErrorKind.Unsupported
            msg.contains("429") || msg.contains("频繁") || msg.contains("rate limit") || msg.contains("too many") ->
                LxSearchErrorKind.RateLimited
            error is IOException || msg.contains("timeout") || msg.contains("超时") ||
                msg.contains("reset") || msg.contains("eof") || msg.contains("502") ||
                msg.contains("503") || msg.contains("504") || msg.contains("500") ||
                msg.contains("connect") || msg.contains("unreachable") -> LxSearchErrorKind.Network
            else -> LxSearchErrorKind.ServiceError
        }
    }

    /**
     * Only transient transport / 5xx / rate-limit errors are retried once inside the per-source
     * timeout budget. Unsupported capabilities, HTTP 4xx client errors, and cancellations are never retried.
     */
    fun isRetryable(error: Throwable): Boolean {
        if (error is CancellationException) return false
        val msg = error.message.orEmpty().lowercase(Locale.ROOT)
        if (Regex("http\\s+40[0-4]").containsMatchIn(msg)) return false
        if (msg.contains("音源状态已变化") || msg.contains("搜索页码不一致") || msg.contains("identity mismatch")) {
            return false
        }
        return when (classify(error)) {
            LxSearchErrorKind.Network, LxSearchErrorKind.RateLimited -> true
            LxSearchErrorKind.Timeout, LxSearchErrorKind.Unsupported, LxSearchErrorKind.ServiceError -> false
        }
    }

    fun formatUserMessage(error: Throwable): String = when (classify(error)) {
        LxSearchErrorKind.Timeout -> "搜索超时"
        LxSearchErrorKind.RateLimited -> "请求频繁，请稍后重试"
        LxSearchErrorKind.Unsupported -> error.message?.takeIf(String::isNotBlank) ?: "当前平台不支持此分类"
        LxSearchErrorKind.Network, LxSearchErrorKind.ServiceError -> SearchErrorText.of(error, "搜索失败")
    }
}

/** Normalized cache key query text (collapses repeated whitespace, case-folded). */
internal fun normalizeSearchCacheQuery(query: String): String =
    query.trim().lowercase(Locale.ROOT).replace(Regex("[\\s\\p{Z}]+"), " ")
