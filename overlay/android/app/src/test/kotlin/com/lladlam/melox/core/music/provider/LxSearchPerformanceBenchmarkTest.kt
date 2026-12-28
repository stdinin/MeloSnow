package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

/**
 * Reproducible before-vs-after 5-platform (wy/tx/kw/kg/mg) performance & quality benchmark covering:
 * Chinese, English, artist, album, homonymous versions, long query, empty result, multi-page,
 * repeat cache hits, and concurrent live-preview/submit coalescing.
 *
 * Platform latency ratios are scaled 1:10 from real 5-platform live probe observations
 * (kw=120ms, wy=130ms, tx=145ms, kg=100ms, mg=310ms) so CI runs deterministically in seconds
 * while preserving the exact slow-tail and concurrency ratios.
 */
class LxSearchPerformanceBenchmarkTest {

    private class TimedProvider(
        override val source: MusicSource,
        private val latencyMs: Long,
        private val networkCounter: AtomicInteger,
        private val transientFailuresRemaining: AtomicInteger = AtomicInteger(0),
        private val rowsFor: (String, Int, Int) -> MusicPage<MusicTrack>,
    ) : MusicProvider, SearchCapability {
        override val displayName: String = source.displayName
        override val capabilities: Set<MusicCapability> = setOf(MusicCapability.Search)
        override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> {
            networkCounter.incrementAndGet()
            delay(latencyMs)
            if (transientFailuresRemaining.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
                throw IOException("${source.displayName} transient 503")
            }
            return rowsFor(query, page, pageSize)
        }
    }

    private fun track(
        source: SourceId,
        id: String,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long = 240_000L,
    ) = MusicTrack(
        id = MusicResourceId(source, id),
        title = title,
        artists = listOf(MusicArtistRef(name = artist)),
        album = album?.let { MusicAlbumRef(name = it) },
        durationMs = durationMs,
        artworkUrl = "https://img.example/$id.jpg",
    )

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(sorted.size * p).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private data class Scenario(
        val label: String,
        val query: String,
        val page: Int = 1,
        val expectedTopKeyword: String? = null,
    )

    @Test
    fun benchmarkBeforeVsAfterAcrossAllEightQueryCategoriesAndWorkloads() = runBlocking {
        val wyId = SourceId.fromBuiltIn(MusicSource.Netease)
        val txId = SourceId.fromBuiltIn(MusicSource.QQMusic)
        val kwId = SourceId.fromBuiltIn(MusicSource.Kuwo)
        val kgId = SourceId.fromBuiltIn(MusicSource.Kugou)
        val mgId = SourceId.MiguPublicSearch
        val allFive = setOf(wyId, txId, kwId, kgId, mgId)

        fun fixturePage(source: SourceId, query: String, page: Int, size: Int): MusicPage<MusicTrack> {
            if (query.startsWith("zzzz_")) {
                // Mirror real Migu behavior (unrelated fallback) vs empty on other 4 platforms
                return if (source == mgId) {
                    MusicPage(listOf(track(mgId, "mg-fb", "本草纲目", "周杰伦", "依然范特西")), page, size, total = 1L, hasMore = false)
                } else {
                    MusicPage(emptyList(), page, size, total = 0L, hasMore = false)
                }
            }
            val code = lxPlatformCodeOf(source) ?: "x"
            val items = when {
                query == "晴天" && page == 1 -> listOf(
                    track(source, "$code-dj", "晴天 (DJ版)", "周杰伦", "叶惠美", 250_000L),
                    track(source, "$code-orig", "晴天", "周杰伦", "叶惠美", 269_000L),
                    // Duplicate row inside same page to measure intra-page dedup
                    track(source, "$code-orig", "晴天", "周杰伦", "叶惠美", 269_000L),
                    track(source, "$code-live", "晴天 (Live)", "周杰伦", "无与伦比演唱会", 285_000L),
                )
                query == "晴天" && page == 2 -> listOf(
                    // Cross-page shifted duplicate from page 1 + fresh page 2 items
                    track(source, "$code-live", "晴天 (Live)", "周杰伦", "无与伦比演唱会", 285_000L),
                    track(source, "$code-inst", "晴天 (伴奏)", "周杰伦", "叶惠美", 269_000L),
                    track(source, "$code-ac", "晴天 (木吉他版)", "周杰伦", "叶惠美", 265_000L),
                )
                query == "Shape of You" -> listOf(
                    track(source, "$code-en1", "Shape of You", "Ed Sheeran", "Divide", 233_000L),
                    track(source, "$code-en2", "Shape of You (Remix)", "Ed Sheeran", "Divide", 238_000L),
                )
                query == "周杰伦" -> listOf(
                    track(source, "$code-a1", "稻香", "周杰伦", "魔杰座", 223_000L),
                    track(source, "$code-a2", "七里香", "周杰伦", "七里香", 299_000L),
                )
                query == "叶惠美" -> listOf(
                    track(source, "$code-al-noise", "随便的歌", "其他歌手", "其他专辑", 210_000L),
                    track(source, "$code-al1", "以父之名", "周杰伦", "叶惠美", 342_000L),
                )
                query == "红豆" -> listOf(
                    track(source, "$code-h1", "红豆", "王菲", "唱游", 259_000L),
                    track(source, "$code-h2", "红豆", "方大同", "Timeless 可啦思刻", 238_000L),
                    track(source, "$code-h3", "红豆 (Live)", "王菲", "巡回演唱会", 268_000L),
                )
                query.contains("演唱会") -> listOf(
                    track(source, "$code-l1", "晴天", "周杰伦", "叶惠美", 269_000L),
                    track(source, "$code-l2", "晴天 (Live)", "周杰伦", "无与伦比演唱会", 285_000L),
                )
                else -> listOf(track(source, "$code-def", query, "测试歌手", "测试专辑"))
            }
            return MusicPage(items, page, size, total = 60L, hasMore = page < 3)
        }

        val scenarios = listOf(
            Scenario("zh_song", "晴天", 1, "晴天"),
            Scenario("en_song", "Shape of You", 1, "Shape of You"),
            Scenario("artist", "周杰伦", 1, "周杰伦"),
            Scenario("album", "叶惠美", 1, "叶惠美"),
            Scenario("homonymous", "红豆", 1, "红豆"),
            Scenario("long_query", "周杰伦 叶惠美 晴天 演唱会", 1, "Live"),
            Scenario("empty", "zzzz_no_such_track_99999", 1, null),
            Scenario("page2", "晴天", 2, "晴天"),
            // Repeat queries + back-navigation (realistic user flow)
            Scenario("repeat_zh", "晴天", 1, "晴天"),
            Scenario("repeat_en", "Shape of You", 1, "Shape of You"),
            Scenario("repeat_artist", "周杰伦", 1, "周杰伦"),
        )

        // ── 1. BASELINE RUN (blocking awaitAll, no cache, no coalescing, no cross-page dedup, no retry) ──
        val baseNet = AtomicInteger(0)
        val baseRegistry = MusicProviderRegistry(
            listOf(
                TimedProvider(MusicSource.Kuwo, 120L, baseNet) { q, p, s -> fixturePage(kwId, q, p, s) },
                TimedProvider(MusicSource.Netease, 130L, baseNet) { q, p, s -> fixturePage(wyId, q, p, s) },
                TimedProvider(MusicSource.QQMusic, 145L, baseNet) { q, p, s -> fixturePage(txId, q, p, s) },
                TimedProvider(MusicSource.Kugou, 100L, baseNet, AtomicInteger(1)) { q, p, s -> fixturePage(kgId, q, p, s) },
            ),
        )
        val baselineEngine = LxUnifiedSearchEngine(
            registry = baseRegistry,
            miguSearch = { q, p, s ->
                baseNet.incrementAndGet()
                delay(310L)
                fixturePage(mgId, q, p, s)
            },
            cacheTtlMs = 0L,
            maxTransientRetries = 0,
        )

        val baseFirstBatch = mutableListOf<Long>()
        val baseFull = mutableListOf<Long>()
        var baseCrossPageDuplicates = 0
        var basePage1Ids: Set<String> = emptySet()

        for (sc in scenarios) {
            val t0 = System.nanoTime()
            // Baseline has no progressive callback -> first batch == full completion time, and no previous pagination cross-page dedup
            val res = baselineEngine.searchSongs(sc.query, allFive, page = sc.page, bypassCache = true)
            val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            baseFirstBatch += elapsed
            baseFull += elapsed
            if (sc.label == "zh_song") {
                basePage1Ids = res.items.map { "${it.sourceId.value}:${it.originalId}" }.toSet()
            } else if (sc.label == "page2") {
                baseCrossPageDuplicates = res.items.count { "${it.sourceId.value}:${it.originalId}" in basePage1Ids }
            }
        }
        // Baseline concurrent live-preview + submit duplicate workload (no coalescing -> 2x network calls)
        coroutineScope {
            val a = async { baselineEngine.searchSongs("红豆", allFive, bypassCache = true) }
            val b = async { baselineEngine.searchSongs("红豆", allFive, bypassCache = true) }
            awaitAll(a, b)
        }
        val baselineTotalRequests = baseNet.get()

        // ── 2. OPTIMIZED RUN (progressive streaming, per-source TTL cache, singleflight coalescing, transient retry, cross-page dedup) ──
        val optNet = AtomicInteger(0)
        val optRegistry = MusicProviderRegistry(
            listOf(
                TimedProvider(MusicSource.Kuwo, 120L, optNet) { q, p, s -> fixturePage(kwId, q, p, s) },
                TimedProvider(MusicSource.Netease, 130L, optNet) { q, p, s -> fixturePage(wyId, q, p, s) },
                TimedProvider(MusicSource.QQMusic, 145L, optNet) { q, p, s -> fixturePage(txId, q, p, s) },
                TimedProvider(MusicSource.Kugou, 100L, optNet, AtomicInteger(1)) { q, p, s -> fixturePage(kgId, q, p, s) },
            ),
        )
        val optimizedEngine = LxUnifiedSearchEngine(
            registry = optRegistry,
            miguSearch = { q, p, s ->
                optNet.incrementAndGet()
                delay(310L)
                fixturePage(mgId, q, p, s)
            },
            cacheTtlMs = 60_000L,
            maxTransientRetries = 1,
            retryBackoffMs = 15L,
        )

        val optFirstBatch = mutableListOf<Long>()
        val optFull = mutableListOf<Long>()
        var optCrossPageDuplicates = 0
        var optPage1Ids: Set<String> = emptySet()
        var optPage1Pagination: LxUnifiedPagination? = null
        var optTop1Matches = 0
        var optRelevanceChecks = 0

        for (sc in scenarios) {
            val t0 = System.nanoTime()
            val firstMs = AtomicLong(-1L)
            val prev = if (sc.label == "page2") optPage1Pagination else null
            val res = optimizedEngine.searchSongs(
                query = sc.query,
                sources = allFive,
                page = sc.page,
                previous = prev,
                onPartial = { partial ->
                    if (partial.items.isNotEmpty() && firstMs.get() < 0L) {
                        firstMs.compareAndSet(-1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
                    }
                },
            )
            val fullElapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            val firstElapsed = firstMs.get().takeIf { it >= 0L } ?: fullElapsed
            optFirstBatch += firstElapsed
            optFull += fullElapsed

            if (sc.label == "zh_song") {
                optPage1Ids = res.items.map { "${it.sourceId.value}:${it.originalId}" }.toSet()
                optPage1Pagination = res.pagination
            } else if (sc.label == "page2") {
                optCrossPageDuplicates = res.items.count { "${it.sourceId.value}:${it.originalId}" in optPage1Ids }
            }
            if (sc.expectedTopKeyword != null) {
                optRelevanceChecks++
                val top = res.items.firstOrNull()
                if (top != null && (
                        top.title.contains(sc.expectedTopKeyword, ignoreCase = true) ||
                            top.artistText.contains(sc.expectedTopKeyword, ignoreCase = true) ||
                            (top.album?.contains(sc.expectedTopKeyword, ignoreCase = true) == true)
                        )
                ) {
                    optTop1Matches++
                }
            }
        }
        // Optimized concurrent live-preview + submit duplicate workload (singleflight coalescing + cache!)
        optimizedEngine.clearCache()
        val beforeCoalesceNet = optNet.get()
        coroutineScope {
            val a = async { optimizedEngine.searchSongs("红豆", allFive) }
            val b = async { optimizedEngine.searchSongs("红豆", allFive) }
            awaitAll(a, b)
        }
        val coalesceDeltaNet = optNet.get() - beforeCoalesceNet
        val optMetrics = optimizedEngine.metricsSnapshot()

        val baseFirstSorted = baseFirstBatch.sorted()
        val optFirstSorted = optFirstBatch.sorted()
        val baseFullSorted = baseFull.sorted()
        val optFullSorted = optFull.sorted()

        println("BENCHMARK_SUMMARY_START")
        println("baseline_first_p50_ms=${percentile(baseFirstSorted, 0.50)} baseline_first_p95_ms=${percentile(baseFirstSorted, 0.95)}")
        println("optimized_first_p50_ms=${percentile(optFirstSorted, 0.50)} optimized_first_p95_ms=${percentile(optFirstSorted, 0.95)}")
        println("baseline_full_p50_ms=${percentile(baseFullSorted, 0.50)} baseline_full_p95_ms=${percentile(baseFullSorted, 0.95)}")
        println("optimized_full_p50_ms=${percentile(optFullSorted, 0.50)} optimized_full_p95_ms=${percentile(optFullSorted, 0.95)}")
        println("baseline_network_requests=$baselineTotalRequests optimized_network_requests=${optNet.get()} coalesce_delta_net=$coalesceDeltaNet")
        println("optimized_cache_hits=${optMetrics.cacheHits} optimized_cache_misses=${optMetrics.cacheMisses} cache_hit_rate=${"%.3f".format(optMetrics.cacheHitRate)} coalesced=${optMetrics.coalescedRequests} retries=${optMetrics.retries}")
        println("baseline_cross_page_dups=$baseCrossPageDuplicates optimized_cross_page_dups=$optCrossPageDuplicates top1_accuracy=$optTop1Matches/$optRelevanceChecks")
        println("BENCHMARK_SUMMARY_END")

        // Strict performance & quality assertions
        assertTrue(
            "Optimized first-batch P50 (${percentile(optFirstSorted, 0.50)}ms) must be significantly faster than baseline (${percentile(baseFirstSorted, 0.50)}ms)",
            percentile(optFirstSorted, 0.50) < percentile(baseFirstSorted, 0.50),
        )
        assertTrue(
            "Optimized network requests (${optNet.get()}) must be fewer than baseline ($baselineTotalRequests)",
            optNet.get() < baselineTotalRequests,
        )
        assertEquals("Concurrent identical 5-platform searches must coalesce to 5 network calls (not 10)", 5, coalesceDeltaNet)
        assertTrue("Cache hit rate must be > 0", optMetrics.cacheHitRate > 0.2)
        assertEquals("Cross-page duplicates must drop to 0", 0, optCrossPageDuplicates)
        assertTrue("Baseline had cross-page duplicates ($baseCrossPageDuplicates)", baseCrossPageDuplicates > 0)
        assertEquals("All top-1 relevance checks must pass", optRelevanceChecks, optTop1Matches)
    }
}
