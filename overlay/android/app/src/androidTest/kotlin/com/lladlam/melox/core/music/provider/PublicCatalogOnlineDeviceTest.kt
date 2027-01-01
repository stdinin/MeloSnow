package com.lladlam.melox.core.music.provider

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.lladlam.melox.MainActivity
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.remoteconfig.MeloXRemoteConfigConsent
import com.lladlam.melox.ui.search.MeloXSearchLaunchBus
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Explicit opt-in test of public catalog metadata on a disposable device profile. It reads the same two
 * 50-wide pages the detail screen requests, clicks the search result, waits for a page 1 track, then scrolls
 * the detail list until a track that only page 2 brings is on screen.
 */
class PublicCatalogOnlineDeviceTest {
    private val test get() = InstrumentationRegistry.getInstrumentation()
    private val automation get() = test.uiAutomation

    /** Scroll gestures issued so far, for the PASS evidence. */
    private var scrolls = 0

    @Test fun opensKugouArtistAndShowsWorks() = verify(MusicSource.Kugou, "周杰伦", MeloXSearchKind.Artists)

    @Test fun opensKugouPlaylistAndShowsTracks() = verify(MusicSource.Kugou, "轻音乐", MeloXSearchKind.Playlists)

    @Test fun opensKuwoPlaylistAndShowsTracks() = verify(MusicSource.Kuwo, "轻音乐", MeloXSearchKind.Playlists)

    private fun verify(platform: MusicSource, query: String, kind: MeloXSearchKind) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicCatalogOnline") == "true")
        scrolls = 0
        val context = test.targetContext
        check(context.packageName == "io.github.stdinin.melosnow.deviceqa")
        val collection = preload(context, platform, query, kind)
        test.runOnMainSync {
            MeloXSettingsPreferences.setBoolean(context, "onboarding_completed", true)
            MeloXSettingsPreferences.setBoolean(context, "appearance_picker_completed", true)
            MeloXRemoteConfigConsent.reject(context)
            MusicProviderSelectionStore.setUnifiedEnabled(context, false)
            MusicProviderSelectionStore.setSelectedSource(context, platform)
        }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
        val activity = try {
            context.startActivity(intent)
            checkNotNull(test.waitForMonitorWithTimeout(monitor, START_MS)) { "MainActivity did not start" }
        } finally {
            test.removeMonitor(monitor)
        }
        try {
            test.runOnMainSync { MeloXSearchLaunchBus.post(query, kind) }
            val started = SystemClock.elapsedRealtime()
            val name = "source=${collection.source.value} kind=$kind title=${collection.title}"
            try {
                await("clickable search result", SEARCH_MS, FIRST_SCROLL_MS) { clickRow(collection.title).takeIf { it } }
                val page1Track = await("page 1 of ${collection.title}", PAGE_MS, HERO_MS, { dragUp(GENTLE_DRAG) }) {
                    visibleTitle(collection.page1Titles)
                }
                Log.i(TAG, "$name page 1 track=$page1Track scrolls=$scrolls")
                val page2Track = if (collection.page2Titles.isEmpty()) {
                    Log.i(TAG, "$name page 2 skipped: no title that page 1 does not already have")
                    null
                } else {
                    await("page 2 of ${collection.title}", PAGE2_MS, SETTLE_MS) { visibleTitle(collection.page2Titles) }
                }
                Log.i(TAG, "PASS source=${collection.source.value} kind=$kind page1Track=$page1Track " +
                    "page2Track=${page2Track ?: "none"} scrolls=$scrolls viewMs=${SystemClock.elapsedRealtime() - started}")
            } catch (failure: Throwable) {
                Log.e(TAG, "FAIL $name scrolls=$scrolls visible=${visibleSummary()}", failure)
                throw failure
            }
        } finally {
            test.runOnMainSync { activity.finish() }
            awaitDestroyed(activity)
        }
    }

    /** Reads the same two 50-wide pages the detail screen requests, so the screen can be checked against them. */
    private fun preload(context: Context, platform: MusicSource, query: String, kind: MeloXSearchKind): Collection = runBlocking {
        val source = SourceId.fromBuiltIn(platform)
        val registry = MeloXMusicProviders.create(context)
        val engine = LxUnifiedSearchEngine(registry)
        if (kind == MeloXSearchKind.Artists) {
            val artist = requireNotNull(
                engine.searchArtists(query, setOf(source), pageSizePerProvider = SEARCH_PAGE_SIZE).items.firstOrNull { it.raw.name == query }
            ) { "Artist search has no exact match for $query" }.raw
            val reader = registry[source] as ArtistCapability
            val detail = reader.artistDetail(artist, 1, PAGE_SIZE)
            check(detail.summary.id == artist.id) { "Artist detail is for ${detail.summary.id.value}, not ${artist.id.value}" }
            collection(source, artist.name, emptyList(), detail.tracks, detail.hasMore, detail.totalTracks) { reader.artistDetail(artist, 2, PAGE_SIZE).tracks }
        } else {
            val rows = engine.searchPlaylists(query, setOf(source), pageSizePerProvider = SEARCH_PAGE_SIZE).items
            require(rows.isNotEmpty()) { "Playlist search has no results for $query" }
            // Rows are opened by title, so a title shared by several results cannot be opened reliably.
            val playlist = (rows.firstOrNull { row -> rows.count { it.raw.title == row.raw.title } == 1 } ?: rows.first()).raw
            val reader = registry[source] as PlaylistCapability
            val detail = reader.playlistDetail(playlist, 1, PAGE_SIZE)
            check(detail.summary.id == playlist.id) { "Playlist detail is for ${detail.summary.id.value}, not ${playlist.id.value}" }
            // The header may show the creator of the searched row or of the detail, so both stay out of the probes.
            collection(
                source, playlist.title, listOfNotNull(detail.summary.creatorName, playlist.creatorName),
                detail.tracks, detail.hasMore, detail.total,
            ) { reader.playlistDetail(playlist, 2, PAGE_SIZE).tracks }
        }
    }

    /**
     * Checks page 1 against what was searched and works out which titles only page 2 brings on screen. The hero and the toolbar
     * show the collection's title and [creator], so a track of that name is left out of both probes: it cannot prove a row is on screen.
     */
    private suspend fun collection(
        source: SourceId, title: String, creator: List<String>, tracks: List<MusicTrack>, hasMore: Boolean?, total: Long?, second: suspend () -> List<MusicTrack>,
    ): Collection {
        check(tracks.isNotEmpty()) { "$title: page 1 has no tracks" }
        val foreign = tracks.firstOrNull { it.id.sourceId != source }
        check(foreign == null) { "$title: page 1 track ${foreign?.id?.value} comes from source ${foreign?.id?.sourceId?.value}" }
        // The detail screen asks for page 2 by this rule; only an explicit `hasMore == true` makes its content mandatory.
        val paged = hasMore ?: (total?.let { it > PAGE_SIZE } ?: (tracks.size >= PAGE_SIZE))
        val next = if (paged) second() else null
        if (hasMore == true) {
            val page2 = checkNotNull(next) { "$title: page 2 was not read" }
            check(page2.isNotEmpty()) { "$title: page 1 says there is more, but page 2 is empty" }
            check(page2.map { it.id } != tracks.map { it.id }) { "$title: page 2 repeats page 1" }
        }
        val page1AllTitles = tracks.map { it.title }.toSet()
        val header = (creator + title).map { it.trim() }.toSet()
        val page2Titles = next.orEmpty().map { it.title }.filter { it.isNotBlank() && it.trim() !in header && it !in page1AllTitles }.toSet()
        Log.i(TAG, "preload source=${source.value} title=$title hasMore=$hasMore total=$total page1=${tracks.size} " +
            "page2=${next?.size ?: 0} page2Distinct=${page2Titles.size}")
        return Collection(
            source, title,
            tracks.take(PAGE1_PROBES).map { it.title }.filter { it.isNotBlank() && it.trim() !in header }.toSet(),
            page2Titles,
        )
    }

    /**
     * Polls [probe] for up to [timeoutMs] and returns its first non-null result. After [firstScrollMs] without a hit it
     * scrolls with [scroll], then again every [SETTLE_MS].
     */
    private fun <T : Any> await(
        label: String, timeoutMs: Long, firstScrollMs: Long, scroll: () -> Boolean = { scrollPage() }, probe: () -> T?,
    ): T {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var nextScroll = SystemClock.elapsedRealtime() + firstScrollMs
        while (SystemClock.elapsedRealtime() < end) {
            probe()?.let { return it }
            if (SystemClock.elapsedRealtime() >= nextScroll && scroll()) {
                scrolls++
                nextScroll = SystemClock.elapsedRealtime() + SETTLE_MS
            }
            Thread.sleep(POLL_MS)
        }
        error("Timed out waiting for $label after $scrolls scrolls")
    }

    /**
     * Clicks the visible, read-only node showing [title] itself when it is clickable, as a merged Compose row is, else its clickable
     * ancestor; false while it is not on screen.
     */
    private fun clickRow(title: String): Boolean {
        var node: AccessibilityNodeInfo? = findText(automation.rootInActiveWindow, title) ?: return false
        while (node != null) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            node = node.parent
        }
        return false
    }

    /** The first of [titles] that is on screen as a visible, read-only text. */
    private fun visibleTitle(titles: Set<String>): String? {
        val onScreen = readOnlyTexts()
        return titles.firstOrNull { it in onScreen }
    }

    /** Every text a visible, read-only node shows, each line of a merged node on its own; one tree walk serves any number of titles. */
    private fun readOnlyTexts(): Set<String> = buildSet {
        walk(automation.rootInActiveWindow) { node, _ ->
            if (node.isVisibleToUser && !node.isEditable) addAll(shownTexts(node))
        }
    }

    /** One page down through the accessibility tree; a drag takes over when the action moves nothing. */
    private fun scrollPage(): Boolean {
        val before = visibleTexts()
        val list = scrollingList()
        if (list != null && list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            SystemClock.sleep(SCROLL_SETTLE_MS)
            if (before != visibleTexts()) return true
        }
        return dragUp(PAGE_DRAG)
    }

    /** The biggest scrollable container; a nested list wins over a pager of the same size. */
    private fun scrollingList(): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        var bestDepth = 0
        walk(automation.rootInActiveWindow) { node, depth ->
            val bounds = Rect().also { node.getBoundsInScreen(it) }
            val area = bounds.width().toLong() * bounds.height()
            val scrollable = node.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD || it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            if (scrollable && (area > bestArea || (area == bestArea && depth > bestDepth))) {
                best = node
                bestArea = area
                bestDepth = depth
            }
        }
        return best
    }

    /** A slow vertical drag over [fraction] of the list height, released at rest so nothing flings. */
    private fun dragUp(fraction: Float): Boolean {
        val area = Rect()
        scrollingList()?.getBoundsInScreen(area)
        if (area.isEmpty) automation.rootInActiveWindow?.getBoundsInScreen(area)
        if (area.isEmpty) return false
        val x = area.centerX().toFloat()
        val start = area.top + area.height() * (fraction + 0.15F)
        val end = area.top + area.height() * 0.15F
        val down = SystemClock.uptimeMillis()
        fun inject(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            automation.injectInputEvent(event, true)
            event.recycle()
        }
        inject(MotionEvent.ACTION_DOWN, start)
        for (step in 1..8) {
            SystemClock.sleep(20L)
            inject(MotionEvent.ACTION_MOVE, start + (end - start) * step / 8)
        }
        SystemClock.sleep(250L)
        inject(MotionEvent.ACTION_UP, end)
        return true
    }

    /** `finish()` only schedules destruction; wait for it so the next test starts from a clean task. */
    private fun awaitDestroyed(activity: Activity) {
        val end = SystemClock.elapsedRealtime() + DESTROY_MS
        while (SystemClock.elapsedRealtime() < end) {
            var destroyed = false
            test.runOnMainSync { destroyed = activity.isDestroyed }
            if (destroyed) return
            SystemClock.sleep(POLL_MS)
        }
        Log.w(TAG, "MainActivity is still not destroyed 5s after finish()")
    }

    /** Every visible text of the current window, in tree order. */
    private fun visibleTexts(): List<String> = buildList {
        walk(automation.rootInActiveWindow) { node, _ ->
            if (node.isVisibleToUser) node.text?.toString()?.takeIf(String::isNotBlank)?.let { add(it) }
        }
    }

    /** The head of the visible texts, each cut short, as a summary of the active window for the failure log. */
    private fun visibleSummary(): List<String> = visibleTexts().take(VISIBLE_LOG_LIMIT).map { it.take(TEXT_LOG_LIMIT) }

    private fun walk(node: AccessibilityNodeInfo?, depth: Int = 0, visit: (AccessibilityNodeInfo, Int) -> Unit) {
        node ?: return
        visit(node, depth)
        for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1, visit)
    }

    /** [node]'s text as a whole and each of its lines, as is and trimmed; Compose merges a row's texts into one node joined by '\n'. */
    private fun shownTexts(node: AccessibilityNodeInfo): List<String> {
        val text = node.text?.toString() ?: return emptyList()
        return buildList {
            add(text)
            text.split('\n').forEach { line ->
                add(line)
                add(line.trim())
            }
        }
    }

    /** A visible, read-only node whose text is [text] or has it as a line; the search field holds the query too and must not match. */
    private fun findText(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isVisibleToUser && !node.isEditable && text in shownTexts(node)) return node
        for (i in 0 until node.childCount) findText(node.getChild(i), text)?.let { return it }
        return null
    }

    /** The collection the test opens, with the track titles each page has to bring on screen. */
    private class Collection(val source: SourceId, val title: String, val page1Titles: Set<String>, val page2Titles: Set<String>)

    private companion object {
        const val TAG = "PublicCatalogQA"
        const val PAGE_SIZE = 50
        const val SEARCH_PAGE_SIZE = 20
        // Only the head of page 1 has to be on screen: a row may be filtered, merged or deduplicated before it is rendered.
        const val PAGE1_PROBES = 10
        const val START_MS = 90_000L
        const val SEARCH_MS = 75_000L
        const val PAGE_MS = 75_000L
        const val PAGE2_MS = 150_000L
        // The detail screen opens on a hero that can hold the first track below the fold; let it settle before a gentle drag.
        const val HERO_MS = 5_000L
        const val FIRST_SCROLL_MS = 3_000L
        const val SETTLE_MS = 1_200L
        const val POLL_MS = 180L
        const val SCROLL_SETTLE_MS = 350L
        const val DESTROY_MS = 5_000L
        // Share of the list height a drag covers: enough to clear the hero, or most of a page.
        const val GENTLE_DRAG = 0.35F
        const val PAGE_DRAG = 0.6F
        const val VISIBLE_LOG_LIMIT = 40
        const val TEXT_LOG_LIMIT = 40
    }
}
