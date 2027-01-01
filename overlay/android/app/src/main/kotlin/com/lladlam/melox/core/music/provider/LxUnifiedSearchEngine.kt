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
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * LX Music-style unified search engine supporting songs, artists, albums, playlists,
 * suggestions, history, pagination, per-source timeout isolation, error isolation,
 * progressive first-platform streaming, per-source TTL caching, and singleflight coalescing.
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
    cacheTtlMs: Long = LxSearchResultCache.DEFAULT_TTL_MS,
    cacheMaxEntries: Int = LxSearchResultCache.DEFAULT_MAX_ENTRIES,
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    private val retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS,
    private val suggestionHedgeDelayMs: Long = DEFAULT_SUGGESTION_HEDGE_DELAY_MS,
    nanoTime: () -> Long = System::nanoTime,
) {
    private val paginationIdentity = Any()
    private val resultCache = LxSearchResultCache(
        maxEntries = cacheMaxEntries,
        ttlMs = cacheTtlMs,
        nanoTime = nanoTime,
    )
    private val coalescer = LxInFlightCoalescer<LxSearchSourceKey>()
    private val metrics = LxSearchMetricsCollector()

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
        require(maxTransientRetries >= 0) { "maxTransientRetries must be non-negative" }
        require(retryBackoffMs >= 0L) { "retryBackoffMs must be non-negative" }
        require(suggestionHedgeDelayMs >= 0L) { "suggestionHedgeDelayMs must be non-negative" }
    }

    fun metricsSnapshot(): LxSearchMetricsSnapshot = metrics.snapshot()

    fun resetMetrics() = metrics.reset()

    fun clearCache() = resultCache.clear()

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
        bypassCache: Boolean = false,
        onPartial: (suspend (LxUnifiedPageResult<LxUnifiedSongItem>) -> Unit)? = null,
    ): LxUnifiedPageResult<LxUnifiedSongItem> {
        fun wrap(raw: LxUnifiedPageResult<MusicTrack>): LxUnifiedPageResult<LxUnifiedSongItem> {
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
                pendingSources = raw.pendingSources,
                isPartial = raw.isPartial,
            )
        }
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Songs,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            bypassCache = bypassCache,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                val search = provider as? SearchCapability
                search?.takeIf { provider.supports(MusicCapability.Search) }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌曲搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchSongs(query = normalized, page = safePage, pageSize = safeSize)
            },
            onPartial = onPartial?.let { emit -> { partialRaw -> emit(wrap(partialRaw)) } },
        )
        return wrap(raw)
    }

    /** Progressive Flow emitting partial snapshots as fast platforms arrive, ending with the final snapshot. */
    fun searchSongsProgressive(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 25,
        previous: LxUnifiedPagination? = null,
        deduplicationMode: LxUnifiedDeduplicationMode = LxUnifiedDeduplicationMode.PreservePerSource,
        bypassCache: Boolean = false,
    ): Flow<LxUnifiedPageResult<LxUnifiedSongItem>> = channelFlow {
        val finalResult = searchSongs(
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            deduplicationMode = deduplicationMode,
            bypassCache = bypassCache,
            onPartial = { partial -> send(partial) },
        )
        send(finalResult)
    }

    suspend fun searchArtists(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
        bypassCache: Boolean = false,
        onPartial: (suspend (LxUnifiedPageResult<LxUnifiedArtistItem>) -> Unit)? = null,
    ): LxUnifiedPageResult<LxUnifiedArtistItem> {
        fun wrap(raw: LxUnifiedPageResult<MusicArtistSummary>): LxUnifiedPageResult<LxUnifiedArtistItem> {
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
                pendingSources = raw.pendingSources,
                isPartial = raw.isPartial,
            )
        }
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Artists,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            bypassCache = bypassCache,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf {
                    provider is ArtistCapability && provider.supports(MusicCapability.Artists)
                }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌手搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchArtists(query = normalized, page = safePage, pageSize = safeSize)
            },
            onPartial = onPartial?.let { emit -> { partialRaw -> emit(wrap(partialRaw)) } },
        )
        return wrap(raw)
    }

    suspend fun searchAlbums(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
        bypassCache: Boolean = false,
        onPartial: (suspend (LxUnifiedPageResult<LxUnifiedAlbumItem>) -> Unit)? = null,
    ): LxUnifiedPageResult<LxUnifiedAlbumItem> {
        fun wrap(raw: LxUnifiedPageResult<MusicAlbumSummary>): LxUnifiedPageResult<LxUnifiedAlbumItem> {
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
                pendingSources = raw.pendingSources,
                isPartial = raw.isPartial,
            )
        }
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Albums,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            bypassCache = bypassCache,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf { provider is AlbumCapability }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有专辑搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchAlbums(query = normalized, page = safePage, pageSize = safeSize)
            },
            onPartial = onPartial?.let { emit -> { partialRaw -> emit(wrap(partialRaw)) } },
        )
        return wrap(raw)
    }

    suspend fun searchPlaylists(
        query: String,
        sources: Set<SourceId>,
        page: Int = 1,
        pageSizePerProvider: Int = 20,
        previous: LxUnifiedPagination? = null,
        bypassCache: Boolean = false,
        onPartial: (suspend (LxUnifiedPageResult<LxUnifiedPlaylistItem>) -> Unit)? = null,
    ): LxUnifiedPageResult<LxUnifiedPlaylistItem> {
        fun wrap(raw: LxUnifiedPageResult<MusicPlaylistSummary>): LxUnifiedPageResult<LxUnifiedPlaylistItem> {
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
                pendingSources = raw.pendingSources,
                isPartial = raw.isPartial,
            )
        }
        val raw = dispatchPaged(
            type = LxUnifiedSearchType.Playlists,
            query = query,
            sources = sources,
            page = page,
            pageSizePerProvider = pageSizePerProvider,
            previous = previous,
            bypassCache = bypassCache,
            itemIdOf = { it.id },
            capabilityCheck = { provider ->
                (provider as? CatalogSearchCapability)?.takeIf {
                    provider is PlaylistCapability && provider.supports(MusicCapability.Playlists)
                }
            },
            missingCapabilityMessage = { source -> "${source.displayName} 当前不可用或没有歌单搜索能力" },
            execute = { cap, normalized, safePage, safeSize ->
                cap.searchPlaylists(query = normalized, page = safePage, pageSize = safeSize)
            },
            onPartial = onPartial?.let { emit -> { partialRaw -> emit(wrap(partialRaw)) } },
        )
        return wrap(raw)
    }

    /**
     * Multi-platform search suggestions with hedged fast-failover, per-platform timeout isolation,
     * and fallback while preserving primary platform priority and coroutine cancellation.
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

        suspend fun fetchOne(platform: String): List<String> = try {
            withTimeout(suggestionTimeoutMs) {
                suggestionFetcher(platform, normalized)
            }.map(String::trim).filter(String::isNotBlank).distinct().take(maxItems)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

        if (ordered.size >= 2 && suggestionHedgeDelayMs > 0L) {
            val hedged = coroutineScope {
                val primaryJob = async { fetchOne(ordered[0]) }
                val primaryFast: List<String>? = select {
                    primaryJob.onAwait { it }
                    onTimeoutOrDelay(suggestionHedgeDelayMs) { null }
                }
                if (primaryFast != null && primaryFast.isNotEmpty()) {
                    primaryFast
                } else {
                    val secondaryJob = async { fetchOne(ordered[1]) }
                    val winner = if (primaryFast != null) {
                        // Primary already completed empty/failed; just await secondary.
                        secondaryJob.await()
                    } else {
                        // Both primary and secondary are racing: take the first non-empty result.
                        val first = select<Pair<Int, List<String>>> {
                            primaryJob.onAwait { 0 to it }
                            secondaryJob.onAwait { 1 to it }
                        }
                        if (first.second.isNotEmpty()) {
                            if (first.first == 0) secondaryJob.cancel() else primaryJob.cancel()
                            first.second
                        } else {
                            val second = if (first.first == 0) secondaryJob.await() else primaryJob.await()
                            second
                        }
                    }
                    winner
                }
            }
            if (hedged.isNotEmpty()) return hedged
            for (platform in ordered.drop(2)) {
                val cleaned = fetchOne(platform)
                if (cleaned.isNotEmpty()) return cleaned
            }
        } else {
            for (platform in ordered) {
                val cleaned = fetchOne(platform)
                if (cleaned.isNotEmpty()) return cleaned
            }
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
        bypassCache: Boolean,
        itemIdOf: (Item) -> MusicResourceId,
        capabilityCheck: (MusicProvider) -> Cap?,
        missingCapabilityMessage: (SourceId) -> String,
        execute: suspend (Cap, String, Int, Int) -> MusicPage<Item>,
        onPartial: (suspend (LxUnifiedPageResult<Item>) -> Unit)?,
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
        val validPrevious = previous?.takeIf {
            it.identity === paginationIdentity &&
                it.type == type &&
                it.query == normalized &&
                it.sources == sources &&
                it.pageSize == pageSize &&
                it.generation == generation
        }
        val exhausted = validPrevious?.exhaustedAt.orEmpty().toMutableMap()
        val seenKeysBefore = validPrevious?.seenKeysBefore(page).orEmpty()

        val orderedSources = sources.sortedBy { it.value }.filter { source ->
            page <= (exhausted[source] ?: Int.MAX_VALUE)
        }
        if (orderedSources.isEmpty()) {
            return@coroutineScope LxUnifiedPageResult(
                type = type,
                query = normalized,
                page = page,
                items = emptyList(),
                hasMore = false,
                pagination = validPrevious,
            )
        }

        val lifetimes = registry.providerLifetimes()
        val cacheQuery = normalizeSearchCacheQuery(normalized)
        val channel = Channel<Pair<SourceId, Result<MusicPage<Item>>>>(Channel.UNLIMITED)
        val pending = orderedSources.toMutableSet()

        orderedSources.forEach { source ->
            launch {
                try {
                    val outcome = fetchSingleSource(
                        type = type,
                        source = source,
                        query = normalized,
                        cacheQuery = cacheQuery,
                        page = page,
                        pageSize = pageSize,
                        generation = generation,
                        bypassCache = bypassCache,
                        itemIdOf = itemIdOf,
                        capabilityCheck = capabilityCheck,
                        missingCapabilityMessage = missingCapabilityMessage,
                        execute = execute,
                    )
                    channel.send(source to outcome)
                } catch (cancelled: CancellationException) {
                    channel.close(cancelled)
                    throw cancelled
                }
            }
        }

        val collected = linkedMapOf<SourceId, Result<MusicPage<Item>>>()

        fun buildSnapshot(isPartial: Boolean): LxUnifiedPageResult<Item> {
            val atHandoff = registry.providerLifetimes()
            val pages = linkedMapOf<SourceId, MusicPage<Item>>()
            val failures = mutableListOf<UnifiedMusicService.SearchFailure>()

            for (source in orderedSources) {
                val rawResult = collected[source] ?: continue
                val result = if (rawResult.isSuccess && !lifetimes.unchanged(source, atHandoff)) {
                    Result.failure(IllegalStateException("音源状态已变化"))
                } else {
                    rawResult
                }
                result.getOrNull()?.let { pages[source] = it }
                result.exceptionOrNull()?.let { error ->
                    failures += UnifiedMusicService.SearchFailure(
                        source,
                        LxSearchRetryPolicy.formatUserMessage(error),
                    )
                }
            }

            // Cross-page deduplication: suppress items already delivered on pages < current page,
            // while preserving raw upstream hasMore so pagination never truncates early.
            val rawItems = pages.values.flatMap { it.items }
            val filteredItems = if (seenKeysBefore.isEmpty()) {
                rawItems
            } else {
                rawItems.filter { item ->
                    val id = itemIdOf(item)
                    "${id.sourceId.value}:${id.value}" !in seenKeysBefore
                }
            }

            val nextExhausted = exhausted.toMutableMap()
            pages.forEach { (source, result) ->
                val end = nextExhausted[source]
                if (!result.hasMore) nextExhausted[source] = minOf(page, end ?: page)
                else if (end != null && page >= end) nextExhausted.remove(source)
            }

            val nextSeenByPage = if (isPartial) {
                validPrevious?.seenItemKeysByPage.orEmpty()
            } else {
                val currentKeys = filteredItems.mapTo(HashSet(filteredItems.size)) { item ->
                    val id = itemIdOf(item)
                    "${id.sourceId.value}:${id.value}"
                }
                val merged = LinkedHashMap<Int, Set<String>>()
                validPrevious?.seenItemKeysByPage?.forEach { (p, keys) ->
                    if (p != page) merged[p] = keys
                }
                merged[page] = currentKeys
                while (merged.size > MAX_TRACKED_SEEN_PAGES) {
                    val oldest = merged.keys.minOrNull() ?: break
                    merged.remove(oldest)
                }
                merged
            }

            return LxUnifiedPageResult(
                type = type,
                query = normalized,
                page = page,
                items = filteredItems,
                failures = failures,
                pages = pages,
                hasMore = pages.values.any { it.hasMore },
                pagination = if (!isPartial && registry.generation == generation) {
                    LxUnifiedPagination(
                        identity = paginationIdentity,
                        type = type,
                        query = normalized,
                        sources = sources.toSet(),
                        pageSize = pageSize,
                        generation = generation,
                        exhaustedAt = nextExhausted.toMap(),
                        seenItemKeysByPage = nextSeenByPage,
                    )
                } else {
                    validPrevious
                },
                pendingSources = if (isPartial) pending.toSet() else emptySet(),
                isPartial = isPartial,
            )
        }

        try {
            repeat(orderedSources.size) {
                val (source, outcome) = channel.receive()
                collected[source] = outcome
                pending.remove(source)
                if (onPartial != null && pending.isNotEmpty()) {
                    val partial = buildSnapshot(isPartial = true)
                    if (partial.items.isNotEmpty() || partial.failures.isNotEmpty()) {
                        metrics.recordProgressiveEmission()
                        onPartial(partial)
                    }
                }
            }
        } finally {
            channel.close()
        }

        buildSnapshot(isPartial = false)
    }

    private suspend fun <Cap : Any, Item : Any> fetchSingleSource(
        type: LxUnifiedSearchType,
        source: SourceId,
        query: String,
        cacheQuery: String,
        page: Int,
        pageSize: Int,
        generation: Long,
        bypassCache: Boolean,
        itemIdOf: (Item) -> MusicResourceId,
        capabilityCheck: (MusicProvider) -> Cap?,
        missingCapabilityMessage: (SourceId) -> String,
        execute: suspend (Cap, String, Int, Int) -> MusicPage<Item>,
    ): Result<MusicPage<Item>> {
        val provider = searchProvider(source)
        val capability = provider?.let(capabilityCheck)
        if (provider == null || capability == null) {
            return Result.failure(IllegalStateException(missingCapabilityMessage(source)))
        }

        val cacheKey = LxSearchSourceKey(
            type = type,
            sourceId = source,
            normalizedQuery = cacheQuery,
            page = page,
            pageSize = pageSize,
            registryGeneration = generation,
        )

        if (!bypassCache) {
            val cached = resultCache.get<Item>(cacheKey)
            if (cached != null) {
                metrics.recordCacheHit()
                return Result.success(cached)
            }
            metrics.recordCacheMiss()
        }

        return try {
            val pageResult = coalescer.run(
                key = cacheKey,
                onCoalesced = { metrics.recordCoalesced() },
            ) {
                if (!bypassCache) {
                    resultCache.get<Item>(cacheKey)?.let { cached ->
                        metrics.recordCacheHit()
                        return@run cached
                    }
                }
                withTimeout(perSourceTimeoutMs) {
                    var attempt = 0
                    while (true) {
                        metrics.recordNetworkRequest()
                        try {
                            val result = execute(capability, query, page, pageSize)
                            check(registry.generation == generation && searchProvider(source) === provider) { "音源状态已变化" }
                            require(result.page == page) { "音源返回的搜索页码不一致，请重试" }
                            require(result.items.all { itemIdOf(it).sourceId == source }) {
                                "search source identity mismatch"
                            }
                            if (result.items.isNotEmpty()) {
                                resultCache.put(cacheKey, result)
                            }
                            return@withTimeout result
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            if (attempt < maxTransientRetries && LxSearchRetryPolicy.isRetryable(error)) {
                                attempt += 1
                                metrics.recordRetry()
                                if (retryBackoffMs > 0L) delay(retryBackoffMs * attempt)
                                continue
                            }
                            throw error
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    error("unreachable")
                }
            }
            Result.success(pageResult)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            metrics.recordTimeout()
            Result.failure(LxSearchTimeoutException("${source.displayName} 搜索超时"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    companion object {
        const val DEFAULT_PER_SOURCE_TIMEOUT_MS = 10_000L
        const val DEFAULT_SUGGESTION_TIMEOUT_MS = 4_000L
        const val DEFAULT_MAX_TRANSIENT_RETRIES = 1
        const val DEFAULT_RETRY_BACKOFF_MS = 120L
        const val DEFAULT_SUGGESTION_HEDGE_DELAY_MS = 550L
        private const val MAX_TRACKED_SEEN_PAGES = 10

        private fun defaultSuggestionFetcher(): suspend (String, String) -> List<String> {
            val client by lazy { LxTipSearch(MeloXHttpClient.shared) }
            return { platform, query -> client.suggest(platform, query) }
        }
    }
}

private fun <R> kotlinx.coroutines.selects.SelectBuilder<R>.onTimeoutOrDelay(
    timeMillis: Long,
    block: suspend () -> R,
) {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    onTimeout(timeMillis, block)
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
        val score = when {
            label == query -> 2.0
            label.startsWith(query) -> 1.65 + catalogSimilarity(query, label) * 0.25
            label.contains(query) -> 1.35 + catalogSimilarity(query, label) * 0.25
            else -> catalogSimilarity(query, label)
        }
        val source = idOf(item).sourceId
        val rank = ranks.getOrDefault(source, 0)
        ranks[source] = rank + 1
        CatalogRank(item, score, rank)
    }.sortedWith(compareByDescending<CatalogRank<T>> { it.score }.thenBy { it.sourceRank }).map { it.item }
}
