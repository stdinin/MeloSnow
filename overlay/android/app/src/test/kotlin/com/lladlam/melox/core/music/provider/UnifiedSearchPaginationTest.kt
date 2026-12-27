package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class UnifiedSearchPaginationTest {
    private class FakeProvider(
        override val source: MusicSource,
        var lastPage: Int,
    ) : MusicProvider, SearchCapability {
        override val displayName = source.displayName
        override val capabilities = setOf(MusicCapability.Search)
        val calls = mutableListOf<Int>()
        var fail = false
        var returnedPage: Int? = null

        override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> {
            calls += page
            if (fail) error("Temporary failure")
            val tracks = if (page <= lastPage) listOf(
                MusicTrack(MusicResourceId(source, "$page"), "$query $page", emptyList()),
            ) else emptyList()
            return MusicPage(tracks, returnedPage ?: page, pageSize, hasMore = page < lastPage)
        }
    }

    @Test fun exhaustedProvidersAreSkippedOnlyBeyondTheirLastKnownPage() = runBlocking {
        val short = FakeProvider(MusicSource.Kuwo, 1)
        val long = FakeProvider(MusicSource.QQMusic, 4)
        val service = UnifiedMusicService(MusicProviderRegistry(listOf(short, long)))
        val sources = setOf(short.source, long.source)
        val first = service.searchSongs("demo", sources)
        val third = service.searchSongs("demo", sources, page = 3, previous = first.pagination)
        assertEquals(listOf(1), short.calls)
        assertEquals(listOf(1, 3), long.calls)
        assertEquals(listOf(long.source), third.tracks.map { it.id.source })
        val back = service.searchSongs("demo", sources, page = 1, previous = third.pagination)
        assertEquals(listOf(1, 1), short.calls)
        assertEquals(2, back.tracks.size)
        val second = service.searchSongs("demo", sources, page = 2, previous = back.pagination)
        assertEquals(listOf(1, 1), short.calls)
        assertEquals(1, second.tracks.size)
    }

    @Test fun changedQuerySizeWhitelistAndExplicitRefreshDoNotReuseExhaustion() = runBlocking {
        val short = FakeProvider(MusicSource.Kuwo, 1)
        val long = FakeProvider(MusicSource.QQMusic, 5)
        val service = UnifiedMusicService(MusicProviderRegistry(listOf(short, long)))
        val sources = setOf(short.source, long.source)
        val first = service.searchSongs("demo", sources)
        service.searchSongs("another", sources, page = 2, previous = first.pagination)
        service.searchSongs("demo", sources, page = 2, pageSizePerProvider = 30, previous = first.pagination)
        service.searchSongs("demo", setOf(short.source), page = 2, previous = first.pagination)
        service.searchSongs("demo", sources, page = 2) // explicit refresh
        assertEquals(listOf(1, 2, 2, 2, 2), short.calls)
    }

    @Test fun failuresAreNotEndPagesAndBackNavigationCanDiscoverMore() = runBlocking {
        val short = FakeProvider(MusicSource.Kuwo, 1).apply { fail = true }
        val long = FakeProvider(MusicSource.QQMusic, 4)
        val service = UnifiedMusicService(MusicProviderRegistry(listOf(short, long)))
        val sources = setOf(short.source, long.source)
        val failed = service.searchSongs("demo", sources)
        assertEquals(1, failed.failures.size)
        short.fail = false
        val second = service.searchSongs("demo", sources, page = 2, previous = failed.pagination)
        assertEquals(listOf(1, 2), short.calls)
        short.lastPage = 4
        val back = service.searchSongs("demo", sources, page = 2, previous = second.pagination)
        val third = service.searchSongs("demo", sources, page = 3, previous = back.pagination)
        assertEquals(listOf(1, 2, 2, 3), short.calls)
        assertEquals(2, third.tracks.size)
    }

    @Test fun newProviderLifetimeDoesNotReuseAnOldEndPage() = runBlocking {
        val short = FakeProvider(MusicSource.Kuwo, 1)
        val registry = MusicProviderRegistry(listOf(short))
        val service = UnifiedMusicService(registry)
        val sources = setOf(short.source)
        val first = service.searchSongs("demo", sources)
        val plugin = object : MusicProvider {
            override val sourceId = requireNotNull(SourceId.parse("plugin:test.pagination"))
            override val displayName = "Pagination"
            override val capabilities = emptySet<MusicCapability>()
        }
        registry.registerDynamic(plugin)
        short.lastPage = 4
        val second = service.searchSongs("demo", sources, page = 2, previous = first.pagination)
        assertEquals(listOf(1, 2), short.calls)
        assertEquals(short.source, second.tracks.single().id.source)
    }
    @Test fun mismatchedPageIsRejectedWithoutMarkingProviderExhausted() = runBlocking {
        val incorrect = FakeProvider(MusicSource.Kuwo, 2).apply { returnedPage = 1 }
        val healthy = FakeProvider(MusicSource.QQMusic, 4)
        val service = UnifiedMusicService(MusicProviderRegistry(listOf(incorrect, healthy)))
        val sources = setOf(incorrect.source, healthy.source)
        val second = service.searchSongs("demo", sources, page = 2)
        assertEquals(listOf(healthy.source), second.tracks.map { it.id.source })
        assertEquals(listOf(incorrect.source), second.failures.map { it.source })
        assertFalse(second.pages.containsKey(incorrect.sourceId))
        incorrect.returnedPage = null
        incorrect.lastPage = 4
        val third = service.searchSongs("demo", sources, page = 3, previous = second.pagination)
        assertEquals(listOf(2, 3), incorrect.calls)
        assertEquals(2, third.tracks.size)
    }
}
