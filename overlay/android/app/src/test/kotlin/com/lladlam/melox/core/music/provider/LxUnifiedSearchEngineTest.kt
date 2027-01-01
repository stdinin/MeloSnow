package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumDetail
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class LxUnifiedSearchEngineTest {

    private class FakeCatalogProvider(
        override val source: MusicSource,
        private val songHandler: suspend (String, Int, Int) -> MusicPage<MusicTrack> = { _, p, s -> MusicPage(emptyList(), p, s, hasMore = false) },
        private val artistHandler: suspend (String, Int, Int) -> MusicPage<MusicArtistSummary> = { _, p, s -> MusicPage(emptyList(), p, s, hasMore = false) },
        private val albumHandler: suspend (String, Int, Int) -> MusicPage<MusicAlbumSummary> = { _, p, s -> MusicPage(emptyList(), p, s, hasMore = false) },
        private val playlistHandler: suspend (String, Int, Int) -> MusicPage<MusicPlaylistSummary> = { _, p, s -> MusicPage(emptyList(), p, s, hasMore = false) },
    ) : MusicProvider, SearchCapability, CatalogSearchCapability, ArtistCapability, AlbumCapability, PlaylistCapability {
        override val displayName: String = source.displayName
        override val capabilities: Set<MusicCapability> = setOf(
            MusicCapability.Search,
            MusicCapability.Artists,
            MusicCapability.Albums,
            MusicCapability.Playlists,
        )

        override suspend fun searchSongs(query: String, page: Int, pageSize: Int) = songHandler(query, page, pageSize)
        override suspend fun searchArtists(query: String, page: Int, pageSize: Int) = artistHandler(query, page, pageSize)
        override suspend fun searchAlbums(query: String, page: Int, pageSize: Int) = albumHandler(query, page, pageSize)
        override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int) = playlistHandler(query, page, pageSize)
        override suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail = error("unused")
        override suspend fun albumDetail(album: MusicAlbumSummary, page: Int, pageSize: Int): MusicAlbumDetail = error("unused")
        override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail = error("unused")
    }

    private fun track(
        source: MusicSource,
        id: String,
        title: String,
        artist: String = "周杰伦",
        album: String? = "叶惠美",
        durationMs: Long? = 269_000L,
        artworkUrl: String? = "https://img.example/$id.jpg",
        metadata: ProviderTrackMetadata = ProviderTrackMetadata.Empty,
    ) = MusicTrack(
        id = MusicResourceId(source, id),
        title = title,
        artists = listOf(MusicArtistRef(name = artist)),
        album = album?.let { MusicAlbumRef(name = it) },
        artworkUrl = artworkUrl,
        durationMs = durationMs,
        providerMetadata = metadata,
    )

    @Test
    fun miguPublicSongsParticipateOnlyWhenExplicitlySelectedWithoutJsOrAccount() = runBlocking {
        val migu = requireNotNull(SourceId.parse("migu"))
        val wy = SourceId.fromBuiltIn(MusicSource.Netease)
        val calls = AtomicInteger()
        val provider = FakeCatalogProvider(MusicSource.Netease, songHandler = { _, page, size ->
            MusicPage(listOf(track(MusicSource.Netease, "10", "Sample")), page, size, hasMore = false)
        })
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(provider)), miguSearch = { query, page, size ->
            calls.incrementAndGet()
            assertEquals("Sample", query)
            MusicPage(listOf(MusicTrack(MusicResourceId(migu, "100.ABC"), "Sample",
                listOf(MusicArtistRef(name = "Fixture")))), page, size, hasMore = false)
        })
        assertEquals(1, engine.searchSongs("Sample", setOf(wy)).items.size)
        assertEquals(0, calls.get())
        val both = engine.searchSongs("Sample", setOf(wy, migu))
        assertEquals(setOf(wy, migu), both.items.map { it.sourceId }.toSet())
        assertEquals("100.ABC", both.items.single { it.sourceId == migu }.originalId)
        assertEquals(1, calls.get())
        assertTrue(both.failures.isEmpty())
        val unsupported = engine.searchAlbums("Sample", setOf(migu))
        assertTrue(unsupported.allSourcesFailed)
        assertEquals(1, calls.get())
    }

    @Test
    fun chineseAndEnglishKeywordsPreserveUnifiedMetadataAndOriginalIds() = runBlocking {
        val wyMeta = ProviderTrackMetadata.Netease(numericId = 186016L)
        val txMeta = ProviderTrackMetadata.QQMusic(songMid = "0039MnYb0qxYhV", mediaMid = "0039MnYb0qxYhV", numericSongId = 97773L)
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { query, page, pageSize ->
                val item = if (query.contains("晴天")) {
                    track(MusicSource.Netease, "186016", "晴天", "周杰伦", "叶惠美", 269_000L, "https://wy/186016.jpg", wyMeta)
                } else {
                    track(MusicSource.Netease, "29819272", "Love Story", "Taylor Swift", "Fearless", 235_000L, "https://wy/love.jpg", wyMeta)
                }
                MusicPage(listOf(item), page, pageSize, total = 50L, hasMore = true)
            },
        )
        val tx = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            songHandler = { query, page, pageSize ->
                val item = if (query.contains("晴天")) {
                    track(MusicSource.QQMusic, "0039MnYb0qxYhV", "晴天", "周杰伦", "叶惠美", 269_500L, "https://tx/qingtian.jpg", txMeta)
                } else {
                    track(MusicSource.QQMusic, "001LoveStoryMid", "Love Story", "Taylor Swift", "Fearless", 235_000L, "https://tx/love.jpg", txMeta)
                }
                MusicPage(listOf(item), page, pageSize, total = 40L, hasMore = true)
            },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy, tx)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease), SourceId.fromBuiltIn(MusicSource.QQMusic))

        val zh = engine.searchSongs("周杰伦 晴天", sources)
        assertEquals(2, zh.items.size)
        assertTrue(zh.failures.isEmpty())
        assertTrue(zh.hasMore)
        val wyRow = zh.items.first { it.sourceId.builtIn == MusicSource.Netease }
        assertEquals("wy", wyRow.platformCode)
        assertEquals("186016", wyRow.originalId)
        assertEquals("晴天", wyRow.title)
        assertEquals(listOf("周杰伦"), wyRow.artists)
        assertEquals("叶惠美", wyRow.album)
        assertEquals("https://wy/186016.jpg", wyRow.artworkUrl)
        assertEquals(269_000L, wyRow.durationMs)
        assertEquals(wyMeta, wyRow.rawMetadata)

        val en = engine.searchSongs("Love Story", sources)
        assertEquals(2, en.items.size)
        assertEquals(setOf("29819272", "001LoveStoryMid"), en.items.map { it.originalId }.toSet())
    }

    @Test
    fun emptyAndBlankKeywordsReturnEmptyWithoutCallingProviders() = runBlocking {
        val calls = AtomicInteger(0)
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, p, s ->
                calls.incrementAndGet()
                MusicPage(emptyList(), p, s, hasMore = false)
            },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease))

        val empty = engine.searchSongs("", sources)
        val blank = engine.searchSongs("   \t\n  ", sources)
        assertTrue(empty.items.isEmpty())
        assertTrue(blank.items.isEmpty())
        assertFalse(empty.allSourcesFailed)
        assertEquals(0, calls.get())
    }

    @Test
    fun singleSourceTimeoutIsIsolatedAndDoesNotBreakOtherSources() = runBlocking {
        val slow = FakeCatalogProvider(
            source = MusicSource.Kuwo,
            songHandler = { _, p, s ->
                delay(2_000L)
                MusicPage(listOf(track(MusicSource.Kuwo, "99", "晴天")), p, s)
            },
        )
        val fast = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            songHandler = { _, p, s ->
                MusicPage(listOf(track(MusicSource.QQMusic, "tx-1", "晴天")), p, s, hasMore = true)
            },
        )
        val engine = LxUnifiedSearchEngine(
            registry = MusicProviderRegistry(listOf(slow, fast)),
            perSourceTimeoutMs = 120L,
        )
        val result = engine.searchSongs(
            query = "晴天",
            sources = setOf(SourceId.fromBuiltIn(MusicSource.Kuwo), SourceId.fromBuiltIn(MusicSource.QQMusic)),
        )

        assertEquals(1, result.items.size)
        assertEquals(MusicSource.QQMusic, result.items.single().sourceId.builtIn)
        assertFalse(result.allSourcesFailed)
        assertEquals(1, result.failures.size)
        assertEquals(MusicSource.Kuwo, result.failures.single().source)
        assertEquals("搜索超时", result.failures.single().message)
    }

    @Test
    fun emptyResponseFromOneSourceDoesNotBecomeAnAllSourceError() = runBlocking {
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, _, _ -> throw IOException("network down") },
        )
        val tx = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            songHandler = { _, page, size -> MusicPage(emptyList(), page, size, hasMore = false) },
        )
        val wySource = SourceId.fromBuiltIn(MusicSource.Netease)
        val txSource = SourceId.fromBuiltIn(MusicSource.QQMusic)
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy, tx)))

        val result = engine.searchSongs("unmatched title", setOf(wySource, txSource))

        assertTrue(result.items.isEmpty())
        assertFalse(result.allSourcesFailed)
        assertEquals(setOf(txSource), result.pages.keys)
        assertEquals(wySource, result.failures.single().sourceId)
    }

    @Test
    fun allSourcesFailureReportsAllSourcesFailedAndPreservesPerSourceErrors() = runBlocking {
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, _, _ -> throw IOException("network down") },
        )
        val tx = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            songHandler = { _, _, _ -> throw IllegalStateException("rate limited") },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy, tx)))
        val result = engine.searchSongs(
            query = "晴天",
            sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease), SourceId.fromBuiltIn(MusicSource.QQMusic)),
        )

        assertTrue(result.items.isEmpty())
        assertTrue(result.allSourcesFailed)
        assertEquals(2, result.failures.size)
        assertEquals(setOf(MusicSource.Netease, MusicSource.QQMusic), result.failures.map { it.source }.toSet())
    }

    @Test
    fun deduplicatesDuplicatesWhilePreservingSameTitleDifferentVersions() = runBlocking {
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, p, s ->
                MusicPage(
                    items = listOf(
                        track(MusicSource.Netease, "100", "晴天", "周杰伦", durationMs = 269_000L),
                        // Exact same ID duplicate
                        track(MusicSource.Netease, "100", "晴天", "周杰伦", durationMs = 269_000L),
                        // Same-source duplicate recording under another ID
                        track(MusicSource.Netease, "101", "晴天", "周杰伦", durationMs = 270_000L),
                        // Different versions of same title MUST remain distinct
                        track(MusicSource.Netease, "102", "晴天 (Live)", "周杰伦", durationMs = 285_000L),
                        track(MusicSource.Netease, "103", "晴天 (DJ版)", "周杰伦", durationMs = 250_000L),
                        track(MusicSource.Netease, "104", "晴天 (Remix)", "周杰伦", durationMs = 260_000L),
                        track(MusicSource.Netease, "105", "晴天 (伴奏)", "周杰伦", durationMs = 269_000L),
                    ),
                    page = p,
                    pageSize = s,
                )
            },
        )
        val tx = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            songHandler = { _, p, s ->
                MusicPage(
                    items = listOf(
                        track(MusicSource.QQMusic, "tx-100", "晴天", "周杰伦", durationMs = 269_500L),
                    ),
                    page = p,
                    pageSize = s,
                )
            },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy, tx)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease), SourceId.fromBuiltIn(MusicSource.QQMusic))

        // PreservePerSource: deduplicates same-source duplicates (100 & 101 collapsed), keeps TX copy + all 4 variants
        val perSource = engine.searchSongs("晴天", sources, deduplicationMode = LxUnifiedDeduplicationMode.PreservePerSource)
        assertEquals(6, perSource.items.size)
        assertEquals(
            setOf(LxSongVersion.Original, LxSongVersion.Live, LxSongVersion.Dj, LxSongVersion.Remix, LxSongVersion.Instrumental),
            perSource.items.map { it.version }.toSet(),
        )

        // CollapseIdenticalRecording: merges WY + TX Original into 1 primary with alternates, keeps all 4 variants distinct!
        val collapsed = engine.searchSongs("晴天", sources, deduplicationMode = LxUnifiedDeduplicationMode.CollapseIdenticalRecording)
        assertEquals(5, collapsed.items.size)
        val original = collapsed.items.first { it.version == LxSongVersion.Original }
        assertTrue("collapsed alternates should retain other recording IDs", original.alternates.isNotEmpty())
        assertTrue(collapsed.items.any { it.version == LxSongVersion.Live })
        assertTrue(collapsed.items.any { it.version == LxSongVersion.Dj })
        assertTrue(collapsed.items.any { it.version == LxSongVersion.Remix })
        assertTrue(collapsed.items.any { it.version == LxSongVersion.Instrumental })
    }

    @Test
    fun rapidQuerySwitchingCancelsOlderRequestAndDiscardsStaleResults() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = LxUnifiedSearchSession<String>(scope)
            val firstCancelled = CompletableDeferred<Boolean>()
            val latestCompleted = CompletableDeferred<String>()
            val delivered = CopyOnWriteArrayList<String>()

            session.submit(
                block = {
                    try {
                        delay(5_000L)
                        "stale-query-1"
                    } catch (cancelled: CancellationException) {
                        firstCancelled.complete(true)
                        throw cancelled
                    }
                },
                onResult = { delivered += it },
            )
            delay(20L)
            session.submit(
                block = {
                    delay(10L)
                    "latest-query-3"
                },
                onResult = {
                    delivered += it
                    latestCompleted.complete(it)
                },
            )

            assertTrue("Older in-flight search must be cancelled", firstCancelled.await())
            assertEquals("latest-query-3", latestCompleted.await())
            assertEquals(listOf("latest-query-3"), delivered.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun explicitRequestCancellationPropagatesOutOfEngine() {
        val provider = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, _, _ -> throw CancellationException("user cancelled") },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(provider)))
        assertThrows(CancellationException::class.java) {
            runBlocking {
                engine.searchSongs("晴天", setOf(SourceId.fromBuiltIn(MusicSource.Netease)))
            }
        }
    }

    @Test
    fun jiexiangPlaybackOnlyJsSourceIsExcludedFromPublicSearchWithoutBlockingCatalog() = runBlocking {
        // Mirrors actual capability audit of 杰翔聚合音源 v2.4.9: actions = ["musicUrl"] only.
        val jiexiang = LxJsSourceCapability(
            scriptId = "user_api_jiexiang",
            displayName = "杰翔聚合音源",
            enabled = true,
            declaredPlatforms = mapOf(
                "tx" to setOf("musicUrl"),
                "wy" to setOf("musicUrl"),
                "kw" to setOf("musicUrl"),
                "kg" to setOf("musicUrl"),
                "mg" to setOf("musicUrl"),
            ),
        )
        assertFalse(jiexiang.supports(LxJsSourceInterface.Search))
        assertFalse(jiexiang.supports(LxJsSourceInterface.Lyric))
        assertFalse(jiexiang.supports(LxJsSourceInterface.Pic))
        assertFalse(jiexiang.supports(LxJsSourceInterface.Album))
        assertFalse(jiexiang.supports(LxJsSourceInterface.Artist))
        assertTrue(jiexiang.supports(LxJsSourceInterface.MusicUrl))
        assertFalse(jiexiang.canParticipateInSearch)
        assertTrue(jiexiang.canParticipateInPlayback)

        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            songHandler = { _, p, s -> MusicPage(listOf(track(MusicSource.Netease, "1", "稻香")), p, s) },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy)))
        val plan = engine.planSources(
            requestedSources = setOf(SourceId.fromBuiltIn(MusicSource.Netease)),
            jsCapabilities = listOf(jiexiang),
        )

        assertEquals(listOf(SourceId.fromBuiltIn(MusicSource.Netease)), plan.catalogSources)
        assertEquals(1, plan.excludedJsSources.size)
        assertEquals("杰翔聚合音源", plan.excludedJsSources.single().displayName)
        assertTrue(plan.excludedJsSources.single().reason.contains("musicUrl"))

        // Public catalog search still succeeds completely decoupled from Jiexiang search unavailability
        val result = engine.searchSongs("稻香", plan.catalogSources.toSet())
        assertEquals(1, result.items.size)
        assertEquals("稻香", result.items.single().title)
    }

    @Test
    fun multiSourceArtistsAlbumsPlaylistsAndPaginationWorkEndToEnd() = runBlocking {
        val wyCalls = mutableListOf<Int>()
        val txCalls = mutableListOf<Int>()
        val wy = FakeCatalogProvider(
            source = MusicSource.Netease,
            artistHandler = { _, p, s ->
                MusicPage(listOf(MusicArtistSummary(MusicResourceId(MusicSource.Netease, "ar-wy-$p"), "周杰伦")), p, s, hasMore = false)
            },
            albumHandler = { _, p, s ->
                MusicPage(listOf(MusicAlbumSummary(MusicResourceId(MusicSource.Netease, "al-wy-$p"), "叶惠美", trackCount = 11L)), p, s, hasMore = false)
            },
            playlistHandler = { _, p, s ->
                wyCalls += p
                MusicPage(listOf(MusicPlaylistSummary(MusicResourceId(MusicSource.Netease, "pl-wy-$p"), "周杰伦精选", trackCount = 30)), p, s, hasMore = false)
            },
        )
        val tx = FakeCatalogProvider(
            source = MusicSource.QQMusic,
            artistHandler = { _, p, s ->
                MusicPage(listOf(MusicArtistSummary(MusicResourceId(MusicSource.QQMusic, "ar-tx-$p"), "周杰伦")), p, s, hasMore = true)
            },
            albumHandler = { _, p, s ->
                MusicPage(listOf(MusicAlbumSummary(MusicResourceId(MusicSource.QQMusic, "al-tx-$p"), "叶惠美", trackCount = 11L)), p, s, hasMore = true)
            },
            playlistHandler = { _, p, s ->
                txCalls += p
                MusicPage(listOf(MusicPlaylistSummary(MusicResourceId(MusicSource.QQMusic, "pl-tx-$p"), "周杰伦精选", trackCount = 45)), p, s, hasMore = p < 3)
            },
        )
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wy, tx)))
        val sources = setOf(SourceId.fromBuiltIn(MusicSource.Netease), SourceId.fromBuiltIn(MusicSource.QQMusic))

        val artists = engine.searchArtists("周杰伦", sources)
        assertEquals(2, artists.items.size)
        assertTrue(artists.hasMore)

        val albums = engine.searchAlbums("叶惠美", sources)
        assertEquals(2, albums.items.size)
        assertEquals(11L, albums.items.first().trackCount)

        val page1 = engine.searchPlaylists("周杰伦", sources, page = 1)
        assertEquals(2, page1.items.size)
        assertTrue(page1.hasMore)
        assertNotNull(page1.pagination)

        // Page 2 must skip exhausted WY and only query TX (LX maxPages semantics)
        val page2 = engine.searchPlaylists("周杰伦", sources, page = 2, previous = page1.pagination)
        assertEquals(listOf(1), wyCalls)
        assertEquals(listOf(1, 2), txCalls)
        assertEquals(listOf(MusicSource.QQMusic), page2.items.map { it.sourceId.builtIn })
    }

    @Test
    fun suggestionsFallBackAcrossPlatformsAndHistoryDeduplicates() = runBlocking {
        val engine = LxUnifiedSearchEngine(
            registry = MusicProviderRegistry(emptyList()),
            suggestionTimeoutMs = 100L,
            suggestionFetcher = { platform, query ->
                when (platform) {
                    "kw" -> throw IOException("kw down")
                    "wy" -> {
                        delay(500L)
                        listOf("slow")
                    }
                    "tx" -> listOf("$query 晴天", "$query 七里香", "$query 晴天")
                    else -> emptyList()
                }
            },
        )

        val suggestions = engine.suggest("周杰伦", listOf("kw", "wy", "tx"))
        assertEquals(listOf("周杰伦 晴天", "周杰伦 七里香"), suggestions)
        assertTrue(engine.suggest("   ", listOf("tx")).isEmpty())

        val history = LxSearchHistoryController(maxEntries = 3)
        history.record("周杰伦")
        history.record("Taylor Swift")
        history.record("   ")
        history.record("林俊杰")
        history.record("taylor swift")
        assertEquals(listOf("taylor swift", "林俊杰", "周杰伦"), history.list())
        history.record("陈奕迅")
        assertEquals(listOf("陈奕迅", "taylor swift", "林俊杰"), history.list())
        history.remove("林俊杰")
        assertEquals(listOf("陈奕迅", "taylor swift"), history.list())
        history.clear()
        assertTrue(history.list().isEmpty())
    }
}
