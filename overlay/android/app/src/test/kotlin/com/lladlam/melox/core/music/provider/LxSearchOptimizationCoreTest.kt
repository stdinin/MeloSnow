package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LxSearchOptimizationCoreTest {

    private class FakeSongProvider(
        override val source: MusicSource,
        private val handler: suspend (String, Int, Int) -> MusicPage<MusicTrack>,
    ) : MusicProvider, SearchCapability {
        override val displayName: String = source.displayName
        override val capabilities: Set<MusicCapability> = setOf(MusicCapability.Search)
        override suspend fun searchSongs(query: String, page: Int, pageSize: Int) = handler(query, page, pageSize)
    }

    private fun track(
        source: MusicSource,
        id: String,
        title: String,
        artist: String = "周杰伦",
        album: String? = "叶惠美",
    ) = MusicTrack(
        id = MusicResourceId(source, id),
        title = title,
        artists = listOf(MusicArtistRef(name = artist)),
        album = album?.let { MusicAlbumRef(name = it) },
        durationMs = 269_000L,
    )

    @Test
    fun progressiveStreamingEmitsFastPlatformBeforeSlowPlatformCompletes() = runBlocking {
        val fast = FakeSongProvider(MusicSource.Kuwo) { _, p, s ->
            delay(30L)
            MusicPage(listOf(track(MusicSource.Kuwo, "kw-1", "晴天")), p, s, hasMore = true)
        }
        val slow = FakeSongProvider(MusicSource.QQMusic) { _, p, s ->
            delay(320L)
            MusicPage(listOf(track(MusicSource.QQMusic, "tx-1", "晴天")), p, s, hasMore = true)
        }
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(fast, slow)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Kuwo), SourceId.fromBuiltIn(MusicSource.QQMusic))

        val timestamps = CopyOnWriteArrayList<Pair<Boolean, Long>>()
        val startNanos = System.nanoTime()
        val snapshots = engine.searchSongsProgressive("晴天", sources).toList()
        // Measure timestamps via callback API to verify true non-blocking TTFR
        engine.clearCache()
        val finalResult = engine.searchSongs(
            query = "晴天",
            sources = sources,
            onPartial = { partial ->
                timestamps += true to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                assertTrue(partial.isPartial)
                assertEquals(1, partial.items.size)
                assertEquals(MusicSource.Kuwo, partial.items.single().sourceId.builtIn)
                assertEquals(setOf(SourceId.fromBuiltIn(MusicSource.QQMusic)), partial.pendingSources)
            },
        )
        val fullElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertEquals(2, snapshots.size)
        assertTrue(snapshots.first().isPartial)
        assertFalse(snapshots.last().isPartial)
        assertEquals(2, finalResult.items.size)
        assertTrue(finalResult.pendingSources.isEmpty())
        assertTrue("Expected partial emission before slow provider finished", timestamps.isNotEmpty())
        assertTrue("Expected first batch faster than full completion", timestamps.first().second < fullElapsed)
    }

    @Test
    fun perSourceCacheServesRepeatAndPartialFailureRetriesWithoutRefetchingHealthySources() = runBlocking {
        val nowNanos = AtomicLong(1_000_000_000L)
        val wyCalls = AtomicInteger(0)
        val txCalls = AtomicInteger(0)
        val txShouldFail = AtomicInteger(1)

        val wy = FakeSongProvider(MusicSource.Netease) { _, p, s ->
            wyCalls.incrementAndGet()
            MusicPage(listOf(track(MusicSource.Netease, "wy-1", "晴天")), p, s, hasMore = true)
        }
        val tx = FakeSongProvider(MusicSource.QQMusic) { _, p, s ->
            txCalls.incrementAndGet()
            if (txShouldFail.get() > 0) throw IOException("503 temporary")
            MusicPage(listOf(track(MusicSource.QQMusic, "tx-1", "晴天")), p, s, hasMore = true)
        }
        val engine = LxUnifiedSearchEngine(
            registry = MusicProviderRegistry(listOf(wy, tx)),
            cacheTtlMs = 30_000L,
            maxTransientRetries = 0,
            nanoTime = nowNanos::get,
        )
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease), SourceId.fromBuiltIn(MusicSource.QQMusic))

        // First call: wy succeeds (cached), tx fails (NOT cached)
        val first = engine.searchSongs("晴天", sources)
        assertEquals(1, first.items.size)
        assertEquals(1, first.failures.size)
        assertEquals(1, wyCalls.get())
        assertEquals(1, txCalls.get())

        // Retry after tx recovers: wy hits cache (0 network calls!), only tx hits network
        txShouldFail.set(0)
        val second = engine.searchSongs("  晴天  ", sources)
        assertEquals(2, second.items.size)
        assertTrue(second.failures.isEmpty())
        assertEquals(1, wyCalls.get())
        assertEquals(2, txCalls.get())

        // Third call within TTL: both hit cache (0 additional network calls!)
        val third = engine.searchSongs("晴天", sources)
        assertEquals(2, third.items.size)
        assertEquals(1, wyCalls.get())
        assertEquals(2, txCalls.get())
        assertTrue(engine.metricsSnapshot().cacheHits >= 3L)

        // Advance clock past TTL -> cache expires cleanly
        nowNanos.addAndGet(TimeUnit.SECONDS.toNanos(31))
        engine.searchSongs("晴天", sources)
        assertEquals(2, wyCalls.get())
        assertEquals(3, txCalls.get())
    }

    @Test
    fun singleflightCoalescesConcurrentIdenticalRequestsAndHandlesPartialCancellationSafely() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val networkCalls = AtomicInteger(0)
        val wy = FakeSongProvider(MusicSource.Netease) { _, p, s ->
            networkCalls.incrementAndGet()
            started.complete(Unit)
            release.await()
            MusicPage(listOf(track(MusicSource.Netease, "wy-1", "稻香")), p, s)
        }
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease))

        coroutineScope {
            val first = async { engine.searchSongs("稻香", sources) }
            started.await()
            val second = async { engine.searchSongs("稻香", sources) }
            delay(25L)

            // Cancel first waiter; second waiter MUST still receive the shared result!
            first.cancel()
            release.complete(Unit)

            val result = second.await()
            assertEquals(1, result.items.size)
            assertEquals("稻香", result.items.single().title)
            assertEquals(1, networkCalls.get())
            assertEquals(1L, engine.metricsSnapshot().coalescedRequests)
        }
    }

    @Test
    fun transientNetworkErrorRetriesOnceInsideTimeoutWhileUnsupportedDoesNotRetry() = runBlocking {
        val kgAttempts = AtomicInteger(0)
        val kg = FakeSongProvider(MusicSource.Kugou) { _, p, s ->
            if (kgAttempts.incrementAndGet() == 1) throw IOException("connection reset by peer")
            MusicPage(listOf(track(MusicSource.Kugou, "kg-1", "七里香")), p, s)
        }
        val engine = LxUnifiedSearchEngine(
            registry = MusicProviderRegistry(listOf(kg)),
            maxTransientRetries = 1,
            retryBackoffMs = 10L,
        )
        val res = engine.searchSongs("七里香", setOf(SourceId.fromBuiltIn(MusicSource.Kugou)))
        assertEquals(1, res.items.size)
        assertTrue(res.failures.isEmpty())
        assertEquals(2, kgAttempts.get())
        assertEquals(1L, engine.metricsSnapshot().retries)

        // Unsupported category must NOT retry
        val unsupported = engine.searchAlbums("七里香", setOf(SourceId.fromBuiltIn(MusicSource.Kugou)))
        assertTrue(unsupported.allSourcesFailed)
        assertEquals(1L, engine.metricsSnapshot().retries)
    }

    @Test
    fun crossPagePaginationDeduplicatesShiftedItemsWithoutBreakingBackNavigation() = runBlocking {
        val wy = FakeSongProvider(MusicSource.Netease) { _, p, s ->
            when (p) {
                1 -> MusicPage(
                    items = listOf(
                        track(MusicSource.Netease, "1", "晴天"),
                        track(MusicSource.Netease, "2", "晴天 (Live)"),
                    ),
                    page = 1,
                    pageSize = s,
                    total = 6L,
                    hasMore = true,
                )
                2 -> MusicPage(
                    // Upstream shifted item "2" onto page 2 alongside new item "3"
                    items = listOf(
                        track(MusicSource.Netease, "2", "晴天 (Live)"),
                        track(MusicSource.Netease, "3", "晴天 (伴奏)"),
                    ),
                    page = 2,
                    pageSize = s,
                    total = 6L,
                    hasMore = true,
                )
                else -> MusicPage(emptyList(), p, s, total = 6L, hasMore = false)
            }
        }
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease))

        val p1 = engine.searchSongs("晴天", sources, page = 1, pageSizePerProvider = 2)
        assertEquals(listOf("1", "2"), p1.items.map { it.originalId })

        val p2 = engine.searchSongs("晴天", sources, page = 2, pageSizePerProvider = 2, previous = p1.pagination)
        // Duplicate "2" from page 1 is suppressed on page 2, while hasMore stays true
        assertEquals(listOf("3"), p2.items.map { it.originalId })
        assertTrue(p2.hasMore)

        // Going back to page 1 still returns full page 1 (and hits cache!)
        val backToP1 = engine.searchSongs("晴天", sources, page = 1, pageSizePerProvider = 2, previous = p2.pagination)
        assertEquals(listOf("1", "2"), backToP1.items.map { it.originalId })
    }

    @Test
    fun hedgedSuggestionsFailOverQuicklyWhenPrimaryPlatformStalls() = runBlocking {
        val engine = LxUnifiedSearchEngine(
            registry = MusicProviderRegistry(emptyList()),
            suggestionTimeoutMs = 2_000L,
            suggestionHedgeDelayMs = 60L,
            suggestionFetcher = { platform, _ ->
                when (platform) {
                    "kw" -> {
                        delay(1_200L)
                        listOf("慢速建议")
                    }
                    "wy" -> {
                        delay(20L)
                        listOf("晴天 - 周杰伦", "晴天 Live")
                    }
                    else -> emptyList()
                }
            },
        )
        val t0 = System.nanoTime()
        val suggestions = engine.suggest("晴天", listOf("kw", "wy"))
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)

        assertEquals(listOf("晴天 - 周杰伦", "晴天 Live"), suggestions)
        assertTrue("Expected hedged failover well below primary stall (was ${elapsedMs}ms)", elapsedMs < 500L)
    }
}
