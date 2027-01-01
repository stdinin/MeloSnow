package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistDetail
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistDetail
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌单 / 歌手目录搜索以 `capabilities` 声明为准，而不只看实现了哪些接口：
 * 实现了 `searchPlaylists` / `searchArtists` 却未声明 `Playlists` / `Artists` 的音源，
 * 必须像缺接口一样在发请求前被排除；单平台与多平台选择必须严格只查调用方传入的音源。
 */
class LxUnifiedSearchCapabilityTest {

    private class FakeCatalogProvider(
        override val source: MusicSource,
        private val tag: String,
        override val capabilities: Set<MusicCapability>,
        val artistCalls: MutableList<Int> = CopyOnWriteArrayList(),
        val playlistCalls: MutableList<Int> = CopyOnWriteArrayList(),
    ) : MusicProvider, CatalogSearchCapability, PlaylistCapability, ArtistCapability {
        override val displayName: String = source.displayName

        override suspend fun searchArtists(query: String, page: Int, pageSize: Int): MusicPage<MusicArtistSummary> {
            artistCalls += page
            return MusicPage(
                listOf(MusicArtistSummary(MusicResourceId(source, "ar-$tag-$page"), "$tag 歌手")),
                page, pageSize, hasMore = false,
            )
        }

        override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
            playlistCalls += page
            return MusicPage(
                listOf(MusicPlaylistSummary(MusicResourceId(source, "pl-$tag-$page"), "$tag 歌单")),
                page, pageSize, hasMore = false,
            )
        }

        override suspend fun searchAlbums(query: String, page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> = error("unused")
        override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail = error("unused")
        override suspend fun artistDetail(artist: MusicArtistSummary, page: Int, pageSize: Int): MusicArtistDetail = error("unused")
    }

    /** Serves one scripted playlist page per request; throwing from [pageAt] simulates a failed source. */
    private class ScriptedPlaylistProvider(
        override val source: MusicSource,
        private val pageAt: (Int) -> MusicPage<MusicPlaylistSummary>,
    ) : MusicProvider, CatalogSearchCapability, PlaylistCapability {
        override val displayName: String = source.displayName
        override val capabilities: Set<MusicCapability> = setOf(MusicCapability.Search, MusicCapability.Playlists)
        val calls: MutableList<Int> = CopyOnWriteArrayList()

        override suspend fun searchPlaylists(query: String, page: Int, pageSize: Int): MusicPage<MusicPlaylistSummary> {
            calls += page
            return pageAt(page)
        }

        override suspend fun searchAlbums(query: String, page: Int, pageSize: Int): MusicPage<MusicAlbumSummary> = error("unused")
        override suspend fun searchArtists(query: String, page: Int, pageSize: Int): MusicPage<MusicArtistSummary> = error("unused")
        override suspend fun playlistDetail(playlist: MusicPlaylistSummary, page: Int, pageSize: Int): MusicPlaylistDetail = error("unused")
    }

    private val wy = SourceId.fromBuiltIn(MusicSource.Netease)
    private val qq = SourceId.fromBuiltIn(MusicSource.QQMusic)
    private val kw = SourceId.fromBuiltIn(MusicSource.Kuwo)
    private val both = setOf(MusicCapability.Search, MusicCapability.Playlists, MusicCapability.Artists)

    @Test fun providerOmittingDeclaredCapabilityIsExcludedBeforeAnyRequest() = runBlocking {
        // 接口齐全（CatalogSearchCapability + PlaylistCapability + ArtistCapability）但只声明了 Search。
        val undeclared = FakeCatalogProvider(MusicSource.Kuwo, "kw", setOf(MusicCapability.Search))
        // 前提：三个接口都已实现、只是没声明能力 —— 排除必须源于缺声明，而不是缺接口。
        assertTrue(undeclared is CatalogSearchCapability)
        assertTrue(undeclared is PlaylistCapability)
        assertTrue(undeclared is ArtistCapability)
        assertFalse(undeclared.supports(MusicCapability.Playlists))
        assertFalse(undeclared.supports(MusicCapability.Artists))
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(undeclared)))

        val artists = engine.searchArtists("周杰伦", setOf(kw))
        assertTrue(artists.items.isEmpty())
        assertTrue(artists.allSourcesFailed)
        assertEquals(listOf(kw), artists.failures.map { it.sourceId })
        assertTrue(artists.failures.single().message.contains("没有歌手搜索能力"))

        val playlists = engine.searchPlaylists("周杰伦", setOf(kw))
        assertTrue(playlists.items.isEmpty())
        assertTrue(playlists.allSourcesFailed)
        assertEquals(listOf(kw), playlists.failures.map { it.sourceId })
        assertTrue(playlists.failures.single().message.contains("没有歌单搜索能力"))

        // 门控在规划期生效：误声明的音源一次请求都不应发出。
        assertTrue(undeclared.artistCalls.isEmpty())
        assertTrue(undeclared.playlistCalls.isEmpty())
    }

    @Test fun singlePlatformSelectionQueriesOnlyTheChosenSource() = runBlocking {
        val wyProvider = FakeCatalogProvider(MusicSource.Netease, "wy", both)
        val qqProvider = FakeCatalogProvider(MusicSource.QQMusic, "qq", both)
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wyProvider, qqProvider)))

        val artists = engine.searchArtists("周杰伦", setOf(qq))
        assertEquals(listOf("ar-qq-1"), artists.items.map { it.originalId })
        assertEquals(setOf(qq), artists.pages.keys)
        assertTrue(artists.failures.isEmpty())
        assertEquals(listOf(1), qqProvider.artistCalls)
        assertTrue(wyProvider.artistCalls.isEmpty())

        val playlists = engine.searchPlaylists("周杰伦", setOf(wy))
        assertEquals(listOf("pl-wy-1"), playlists.items.map { it.originalId })
        assertEquals(setOf(wy), playlists.pages.keys)
        assertTrue(playlists.failures.isEmpty())
        assertEquals(listOf(1), wyProvider.playlistCalls)
        assertTrue(qqProvider.playlistCalls.isEmpty())
    }

    @Test fun multiPlatformSelectionQueriesExactlyTheDeclaredSources() = runBlocking {
        val wyProvider = FakeCatalogProvider(MusicSource.Netease, "wy", both)
        val qqProvider = FakeCatalogProvider(MusicSource.QQMusic, "qq", setOf(MusicCapability.Search, MusicCapability.Playlists))
        val kwProvider = FakeCatalogProvider(MusicSource.Kuwo, "kw", setOf(MusicCapability.Search, MusicCapability.Artists))
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wyProvider, qqProvider, kwProvider)))

        // 歌手：只声明 Playlists 的 QQ 被排除；网易云 + 酷我各恰好请求一次。
        val artists = engine.searchArtists("周杰伦", setOf(wy, qq, kw))
        assertEquals(setOf("ar-wy-1", "ar-kw-1"), artists.items.map { it.originalId }.toSet())
        assertEquals(setOf(wy, kw), artists.pages.keys)
        assertEquals(listOf(qq), artists.failures.map { it.sourceId })
        assertEquals(listOf(1), wyProvider.artistCalls)
        assertEquals(listOf(1), kwProvider.artistCalls)
        assertTrue(qqProvider.artistCalls.isEmpty())

        // 歌单：只声明 Artists 的酷我被排除；网易云 + QQ 各恰好请求一次。
        val playlists = engine.searchPlaylists("周杰伦", setOf(wy, qq, kw))
        assertEquals(setOf("pl-wy-1", "pl-qq-1"), playlists.items.map { it.originalId }.toSet())
        assertEquals(setOf(wy, qq), playlists.pages.keys)
        assertEquals(listOf(kw), playlists.failures.map { it.sourceId })
        assertEquals(listOf(1), wyProvider.playlistCalls)
        assertEquals(listOf(1), qqProvider.playlistCalls)
        assertTrue(kwProvider.playlistCalls.isEmpty())
    }

    @Test fun pageFailureAndRetryKeepEarlierPagesAndTheExhaustedSourceCursor() = runBlocking {
        fun rows(source: MusicSource, tag: String, number: Int, hasMore: Boolean, vararg ids: String) = MusicPage(
            ids.map { MusicPlaylistSummary(MusicResourceId(source, "pl-$tag-$it"), "$tag 歌单") }, number, 20, hasMore = hasMore,
        )
        // wy keeps paging, qq ends on page 1, kw fails on page 2 once and then re-emits a page-1 row next to a new one.
        val wyProvider = ScriptedPlaylistProvider(MusicSource.Netease) { number -> rows(MusicSource.Netease, "wy", number, number < 3, "$number") }
        val qqProvider = ScriptedPlaylistProvider(MusicSource.QQMusic) { number -> rows(MusicSource.QQMusic, "qq", number, false, "$number") }
        val kwDown = AtomicBoolean(true)
        val kwProvider = ScriptedPlaylistProvider(MusicSource.Kuwo) { number ->
            if (number == 2 && kwDown.get()) throw IOException("connection reset")
            val ids = if (number == 2) arrayOf("1", "2") else arrayOf("$number")
            rows(MusicSource.Kuwo, "kw", number, number < 2, *ids)
        }
        // No in-engine transient retry: the page-2 failure must surface to the caller.
        val engine = LxUnifiedSearchEngine(MusicProviderRegistry(listOf(wyProvider, qqProvider, kwProvider)), maxTransientRetries = 0)
        val sources = setOf(wy, qq, kw)

        val page1 = engine.searchPlaylists("周杰伦", sources)
        assertEquals(setOf("pl-wy-1", "pl-qq-1", "pl-kw-1"), page1.items.map { it.originalId }.toSet())
        assertTrue(page1.hasMore)
        val page1Cursor = requireNotNull(page1.pagination)
        assertEquals(mapOf(qq to 1), page1Cursor.exhaustedAt)

        // Page 2 loses kw: only page-2 rows come back (page 1 is never re-emitted) and the cursor still
        // knows that qq finished on page 1, so it is not queried again.
        val failed = engine.searchPlaylists("周杰伦", sources, page = 2, previous = page1Cursor)
        assertEquals(listOf("pl-wy-2"), failed.items.map { it.originalId })
        assertEquals(listOf(kw), failed.failures.map { it.sourceId })
        assertEquals(setOf(wy), failed.pages.keys)
        assertTrue(failed.hasMore)
        val failedCursor = requireNotNull(failed.pagination)
        assertEquals(mapOf(qq to 1), failedCursor.exhaustedAt)
        assertEquals(page1Cursor.seenItemKeysByPage[1], failedCursor.seenItemKeysByPage[1])
        assertEquals(listOf(1), qqProvider.calls)
        assertEquals(listOf(1, 2), kwProvider.calls)

        // The UI keeps result.pagination after every page, so the retry resumes from the failed page's cursor.
        kwDown.set(false)
        val retried = engine.searchPlaylists("周杰伦", sources, page = 2, previous = failedCursor)
        // kw's re-emitted page-1 row is dropped; only genuinely new rows reach the caller.
        assertEquals(setOf("pl-wy-2", "pl-kw-2"), retried.items.map { it.originalId }.toSet())
        assertTrue(retried.failures.isEmpty())
        assertEquals(setOf(wy, kw), retried.pages.keys)
        assertEquals(mapOf(qq to 1, kw to 2), requireNotNull(retried.pagination).exhaustedAt)
        // The platform that already succeeded is served from cache; only the failed one is fetched again.
        assertEquals(listOf(1, 2), wyProvider.calls)
        assertEquals(listOf(1, 2, 2), kwProvider.calls)

        // Finished sources stay in the cursor: page 3 asks only wy.
        val page3 = engine.searchPlaylists("周杰伦", sources, page = 3, previous = retried.pagination)
        assertEquals(listOf("pl-wy-3"), page3.items.map { it.originalId })
        assertFalse(page3.hasMore)
        assertEquals(mapOf(qq to 1, kw to 2, wy to 3), requireNotNull(page3.pagination).exhaustedAt)
        assertEquals(listOf(1, 2, 3), wyProvider.calls)
        assertEquals(listOf(1), qqProvider.calls)
    }
}
