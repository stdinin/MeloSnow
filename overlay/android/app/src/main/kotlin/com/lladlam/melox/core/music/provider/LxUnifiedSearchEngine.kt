package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.network.LxMiguCatalog
import com.lladlam.melox.core.network.LxTipSearch
import com.lladlam.melox.core.network.MeloXHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * LX Music-style unified search engine supporting songs, artists, albums, playlists,
 * suggestions, history, pagination, per-source timeout isolation, and error isolation.
 *
 * Public search is decoupled from JS playback scripts: scripts without a declared `search`
 * action (such as Jiexiang, which exposes `musicUrl` only) are never bound to search.
 */
class LxUnifiedSearchEngine(
    private val registry: MusicProviderRegistry,
    private val perSourceTimeoutMs: Long = DEFAULT_PER_SOURCE_TIMEOUT_MS,
    private val suggestionTimeoutMs: Long = DEFAULT_SUGGESTION_TIMEOUT_MS,
    private val suggestionFetcher: suspend (platform: String, query: String) -> List<String> = defaultSuggestionFetcher(),
    private val miguSearch: suspend (String, Int, Int) -> MusicPage<MusicTrack> = LxMiguCatalog::search,
) {
    private val paginationIdentity = Any()
    // Migu is a public catalog identity, not a native account or an LX JS
    // plugin. Only expose song search, and only when the caller selects it.
    private val miguProvider = object : MusicProvider, SearchCapability {
        override val sourceId = LxMiguCatalog.source
        override val displayName = "咪咕音乐"
        override val capabilities = setOf(MusicCapability.Search)
        override suspend fun searchSongs(query: String, page: Int, pageSize: Int) =
            miguSearch(query, page, pageSize)
    }

    private fun searchProvider(source: SourceId): MusicProvider? =
        if (source == LxMiguCatalog.source) miguProvider else registry[source]

    init {
        require(perSourceTimeoutMs > 0L) { "perSourceTimeoutMs must be positive" }
        require(suggestionTimeoutMs > 0L) { "suggestionTimeoutMs must be positive" }
    }

    /**
     * Separates public catalog search sources from JS playback scripts.
     * JS sources that do not explicitly declare `search` are excluded with diagnostics
     * without blocking public catalog search.
     */
    fun planSources(
        requestedSources: Set<SourceId>,
        jsCapabilities: List<LxJsSourceCapability> = emptyList(),
    ): LxUnifiedSearchSourcePlan {
        val catalog = requestedSources.sortedBy { it.value }
        val excluded = jsCapabilities.mapNotNull { cap ->
            when {
                !cap.enabled -> LxJsSourceExclusion(cap.scriptId, cap.displayName, "音源未启用")
                !cap.supports(LxJsSourceInterface.Search) -> LxJsSourceExclusion(
                    scriptId = cap.scriptId,
                    displayName = cap.displayName,
                    reason = if (cap.supports(LxJsSourceInterface.MusicUrl)) {
                        "仅支持 musicUrl 播放解析，不支持搜索"
                    } else {
                        "未声明 search 搜索接口"
                    },
                )
                else -> null
            }
        }
        return LxUnifiedSearchSourcePlan(catalogSources = catalog, excludedJsSources = excluded)
    }

    suspend fun searchSongs(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 25,
        previous: LxUnifiedPagination? = null,
        deduplicationMode: LxUnifiedDeduplicationMode = LxUnifiedDeduplicationMode.PreservePerSource,
    ): LxUnifiedPageResult<LxUnifiedSongItem> {
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Songs,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                val search = provider as? SearchCapability
                search?.takeIf { provider.supports(MusicCapability.Search) }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌曲搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchSongs(query = normalized, page = safePage, pageSize = safeSize)
            },
        )
        val rankedItems = lxDeduplicateAndRankSongs(
            keyword = raw.query,
            tracks = raw.items,
            mode = deduplicationMode,
        )
        return LxUnifiedPageResult(
            type = LxUnifiedSearchType.Songs,
            query = raw.query,
            page = raw.page,
            items = rankedItems,
            failures = raw.failures,
            pages = raw.pages,
            hasMore = raw.hasMore,
            pagination = raw.pagination,
        )
    }

    suspend fun searchArtists(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
    ): LxUnifiedPageResult<LxUnifiedArtistItem> {
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Artists,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf { provider is ArtistCapability }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌手搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchArtists(query = normalized, page = safePage, pageSize = safeSize)
            },
        )
        val ranked = rankCatalogItems(raw.query, raw.items, { it.id }, { it.name })
            .map(LxUnifiedArtistItem::fromSummary)
        return LxUnifiedPageResult(
            type = LxUnifiedSearchType.Artists,
            query = raw.query,
            page = raw.page,
            items = ranked,
            failures = raw.failures,
            pages = raw.pages,
            hasMore = raw.hasMore,
            pagination = raw.pagination,
        )
    }

    suspend fun searchAlbums(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
    ): LxUnifiedPageResult<LxUnifiedAlbumItem> {
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Albums,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf { provider is AlbumCapability }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有专辑搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchAlbums(query = normalized, page = safePage, pageSize = safeSize)
            },
        )
        val ranked = rankCatalogItems(
            keyword = raw.query,
            items = raw.items,
            idOf = { it.id },
            labelOf = { album ->
                val artist = album.artists.joinToString(" ") { it.name }
                "${album.title} $artist".trim()
            },
        ).map(LxUnifiedAlbumItem::fromSummary)
        return LxUnifiedPageResult(
            type = LxUnifiedSearchType.Albums,
            query = raw.query,
            page = raw.page,
            items = ranked,
            failures = raw.failures,
            pages = raw.pages,
            hasMore = raw.hasMore,
            pagination = raw.pagination,
        )
    }

    suspend fun searchPlaylists(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
    ): LxUnifiedPageResult<LxUnifiedPlaylistItem> {
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Playlists,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf { provider is PlaylistCapability }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌单搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchPlaylists(query = normalized, page = safePage, pageSize = safeSize)
            },
        )
        val ranked = rankCatalogItems(raw.query, raw.items, { it.id }, { it.title })
            .map(LxUnifiedPlaylistItem::fromSummary)
        return LxUnifiedPageResult(
            type = LxUnifiedSearchType.Playlists,
            query = raw.query,
            page = raw.page,
            items = ranked,
            failures = raw.failures,
            pages = raw.pages,
            hasMore = raw.hasMore,
            pagination = raw.pagination,
        )
    }

    /**
     * Multi-platform search suggestions with per-platform timeout isolation and fallback.
     * Tries platforms in priority order (e.g. primary LX platform first, then fallbacks),
     * preserving coroutine cancellation.
     */
    suspend fun suggest(
        query: String,
        platforms: List<String>,
        maxItems: Int = 10,
        fallbackSearch: (suspend (String) -> List<String>)? = null,
    ): List<String> {
        val normalized = query.trim()
        if (normalized.isEmpty() || maxItems <= 0) return emptyList()
        val ordered = platforms.map(String::trim).filter(String::isNotBlank).distinct()
        for (platform in ordered) {
            val suggestions = try {
                withTimeout(suggestionTimeoutMs) {
                    suggestionFetcher(platform, normalized)
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            val cleaned = suggestions.map(String::trim).filter(String::isNotBlank).distinct().take(maxItems)
            if (cleaned.isNotEmpty()) return cleaned
        }
        if (fallbackSearch == null) return emptyList()
        return try {
            withTimeout(suggestionTimeoutMs) {
                fallbackSearch(normalized)
            }.map(String::trim).filter(String::isNotBlank).distinct().take(maxItems)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun <Cap : Any, Item : Any> dispatchPaged(
        type: LxUnifiedSearchType,
        query: String,
        sources: Set<SourceId>,
        page: Int,
        pageSizePerProvider: Int,
        previous: LxUnifiedPagination?,
        itemIdOf: (Item) -> MusicResourceId,
        capabilityCheck: (MusicProvider) -> Cap?,
        missingCapabilityMessage: (SourceId) -> String,
        execute: suspend (Cap, String, Int, Int) -> MusicPage<Item>,
    ): LxUnifiedPageResult<Item> = coroutineScope {
        val normalized = query.trim()
        if (normalized.isEmpty() || sources.isEmpty()) {
            return@coroutineScope LxUnifiedPageResult(
                type = type,
                query = normalized,
                page = page.coerceAtLeast(1),
                items = emptyList(),
            )
        }
        require(page > 0 && pageSizePerProvider in 1..100 && sources.size <= 64) {
            "Invalid unified search parameters: page=$page, pageSize=$pageSizePerProvider, sources=${sources.size}"
        }
        val generation = registry.generation
        val pageSize = pageSizePerProvider.coerceIn(1, 50)
        val exhausted = previous?.takeIf {
            it.identity === paginationIdentity &&
                it.type == type &&
                it.query == normalized &&
                it.sources == sources &&
                it.pageSize == pageSize &&
                it.generation == generation
        }?.exhaustedAt.orEmpty().toMutableMap()

        val orderedSources = sources.sortedBy { it.value }.filter { source ->
            page <= (exhausted[source] ?: Int.MAX_VALUE)
        }
        val lifetimes = registry.providerLifetimes()
        val requests = orderedSources.map { source ->
            async {
                val provider = searchProvider(source)
                val capability = provider?.let(capabilityCheck)
                if (provider == null || capability == null) {
                    source to Result.failure<MusicPage<Item>>(
                        IllegalStateException(missingCapabilityMessage(source)),
                    )
                } else {
                    source to try {
                        val result = withTimeout(perSourceTimeoutMs) {
                            execute(capability, normalized, page, pageSize)
                        }
                        check(registry.generation == generation && searchProvider(source) === provider) { "音源状态已变化" }
                        require(result.page == page) { "音源返回的搜索页码不一致，请重试" }
                        require(result.items.all { itemIdOf(it).sourceId == source }) {
                            "search source identity mismatch"
                        }
                        Result.success(result)
                    } catch (_: TimeoutCancellationException) {
                        currentCoroutineContext().ensureActive()
                        Result.failure(LxSearchTimeoutException("${source.displayName} 搜索超时"))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                }
            }
        }.awaitAll()

        val atHandoff = registry.providerLifetimes()
        val published = requests.map { (source, result) ->
            source to if (result.isSuccess && !lifetimes.unchanged(source, atHandoff)) {
                Result.failure(IllegalStateException("音源状态已变化"))
            } else {
                result
            }
        }

        val pages = linkedMapOf<SourceId, MusicPage<Item>>()
        published.forEach { (source, result) ->
            result.getOrNull()?.let { pages[source] = it }
        }
        val items = pages.values.flatMap { it.items }

        // Mirror LX Music's per-source `maxPages` boundary tracking:
        // failed or timed-out sources are NOT marked exhausted and stay retryable.
        pages.forEach { (source, result) ->
            val end = exhausted[source]
            if (!result.hasMore) exhausted[source] = minOf(page, end ?: page)
            else if (end != null && page >= end) exhausted.remove(source)
        }

        val failures = published.mapNotNull { (source, result) ->
            result.exceptionOrNull()?.let { error ->
                val message = if (error is LxSearchTimeoutException) {
                    "搜索超时"
                } else {
                    SearchErrorText.of(error, "搜索失败")
                }
                UnifiedMusicService.SearchFailure(source, message)
            }
        }

        LxUnifiedPageResult(
            type = type,
            query = normalized,
            page = page,
            items = items,
            failures = failures,
            pages = pages,
            hasMore = pages.values.any { it.hasMore },
            pagination = if (registry.generation == generation) {
                LxUnifiedPagination(
                    identity = paginationIdentity,
                    type = type,
                    query = normalized,
                    sources = sources.toSet(),
                    pageSize = pageSize,
                    generation = generation,
                    exhaustedAt = exhausted.toMap(),
                )
            } else {
                null
            },
        )
    }

    companion object {
        const val DEFAULT_PER_SOURCE_TIMEOUT_MS = 10_000L
        const val DEFAULT_SUGGESTION_TIMEOUT_MS = 4_000L

        private fun defaultSuggestionFetcher(): suspend (String, String) -> List<String> {
            val client by lazy { LxTipSearch(MeloXHttpClient.shared) }
            return { platform, query -> client.suggest(platform, query) }
        }
    }
}

internal class LxSearchTimeoutException(message: String) : Exception(message)

/**
 * Stateful request coordinator mirroring LX Music's `listInfo.key` staleness guard
 * plus structured coroutine cancellation for rapid search query switching.
 */
class LxUnifiedSearchSession<T>(
    private val scope: CoroutineScope,
) {
    private val activeToken = AtomicLong(0L)
    private val activeJob = AtomicReference<Job?>(null)
    private val requestLock = Any()

    val currentToken: Long
        get() = activeToken.get()

    /**
     * Cancels any in-flight search immediately and launches [block] under a new monotonic token.
     * [onResult] is invoked ONLY if this request is still the latest active request.
     */
    fun submit(
        block: suspend () -> T,
        onResult: (T) -> Unit,
        onError: (Throwable) -> Unit = {},
    ): Long {
        // Publish the new job before starting it: immediate dispatchers can
        // invoke onResult synchronously and submit another request reentrantly.
        val (token, job, previous) = synchronized(requestLock) {
            val token = activeToken.incrementAndGet()
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = block()
                    synchronized(requestLock) {
                        if (activeToken.get() == token) onResult(result)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    synchronized(requestLock) {
                        if (activeToken.get() == token) onError(error)
                    }
                }
            }
            Triple(token, job, activeJob.getAndSet(job))
        }
        previous?.cancel()
        job.start()
        return token
    }

    /** Cancels any active request and invalidates pending completions. */
    fun cancel() {
        val previous = synchronized(requestLock) {
            activeToken.incrementAndGet()
            activeJob.getAndSet(null)
        }
        previous?.cancel()
    }
}

/**
 * Platform-independent search history controller matching LX Music & MeloSnow rules:
 * trims whitespace, ignores blanks, deduplicates case-insensitively (moving to front),
 * and caps at [maxEntries].
 */
class LxSearchHistoryController(
    private val maxEntries: Int = 20,
    initial: List<String> = emptyList(),
) {
    private val entries = ArrayDeque<String>()

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        initial.asReversed().forEach(::record)
    }

    @Synchronized
    fun list(): List<String> = entries.toList()

    @Synchronized
    fun record(keyword: String): List<String> {
        val clean = keyword.trim()
        if (clean.isEmpty()) return entries.toList()
        entries.removeAll { it.equals(clean, ignoreCase = true) }
        entries.addFirst(clean)
        while (entries.size > maxEntries) entries.removeLast()
        return entries.toList()
    }

    @Synchronized
    fun remove(keyword: String): List<String> {
        entries.removeAll { it.equals(keyword.trim(), ignoreCase = true) }
        return entries.toList()
    }

    @Synchronized
    fun clear(): List<String> {
        entries.clear()
        return emptyList()
    }
}

private val catalogWhitespace = Regex("[\\s\\p{Z}]+")

private fun normalizeCatalogText(text: String): String =
    text.take(512).trim().lowercase(Locale.ROOT).replace(catalogWhitespace, " ").take(192)

private fun catalogSimilarity(query: String, candidate: String): Double {
    if (query.isEmpty() || candidate.isEmpty()) return 0.0
    if (query == candidate) return 1.0
    val distances = IntArray(query.length + 1) { it }
    for ((i, char) in candidate.withIndex()) {
        var diagonal = distances[0]
        distances[0] = i + 1
        for (j in 1..query.length) {
            val previous = distances[j]
            distances[j] = minOf(
                previous + 1,
                distances[j - 1] + 1,
                diagonal + if (query[j - 1] == char) 0 else 1,
            )
            diagonal = previous
        }
    }
    return 1.0 - distances.last().toDouble() / maxOf(query.length, candidate.length)
}

private data class CatalogRank<T>(val item: T, val score: Double, val sourceRank: Int)

private fun <T> rankCatalogItems(
    keyword: String,
    items: List<T>,
    idOf: (T) -> MusicResourceId,
    labelOf: (T) -> String,
): List<T> {
    val unique = items.distinctBy(idOf)
    val query = normalizeCatalogText(keyword)
    if (query.isEmpty() || unique.map { idOf(it).sourceId }.distinct().size < 2) return unique
    val ranks = mutableMapOf<SourceId, Int>()
    return unique.map { item ->
        val label = normalizeCatalogText(labelOf(item))
        val score = if (label == query) 1.0 else catalogSimilarity(query, label)
        val source = idOf(item).sourceId
        val rank = ranks.getOrDefault(source, 0)
        ranks[source] = rank + 1
        CatalogRank(item, score, rank)
    }.sortedWith(compareByDescending<CatalogRank<T>> { it.score }.thenBy { it.sourceRank }).map { it.item }
}
