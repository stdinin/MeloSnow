package com.lladlam.melox.core.music.provider

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.lladlam.melox.MainActivity
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import com.lladlam.melox.core.network.MeloXSearchKind
import com.lladlam.melox.core.remoteconfig.MeloXRemoteConfigConsent
import com.lladlam.melox.ui.search.MeloXSearchLaunchBus
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit opt-in test of public catalog metadata on a disposable device profile. */
class PublicCatalogOnlineDeviceTest {
    private val test get() = InstrumentationRegistry.getInstrumentation()

    @Test fun opensKugouArtistAndShowsWorks() = verify(MusicSource.Kugou, "周杰伦", MeloXSearchKind.Artists)

    @Test fun opensKugouPlaylistAndShowsTracks() = verify(MusicSource.Kugou, "轻音乐", MeloXSearchKind.Playlists)

    @Test fun opensKuwoPlaylistAndShowsTracks() = verify(MusicSource.Kuwo, "轻音乐", MeloXSearchKind.Playlists)

    private fun verify(platform: MusicSource, query: String, kind: MeloXSearchKind) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicCatalogOnline") == "true")
        val context = test.targetContext
        check(context.packageName == "io.github.stdinin.melosnow.deviceqa")
        val source = SourceId.fromBuiltIn(platform)
        val registry = MeloXMusicProviders.create(context)
        val engine = LxUnifiedSearchEngine(registry)
        val (title, firstTrack) = runBlocking {
            if (kind == MeloXSearchKind.Artists) {
                val search = engine.searchArtists(query, setOf(source), pageSizePerProvider = 20)
                val artist = requireNotNull(search.items.firstOrNull { it.raw.name == query }).raw
                val detail = (registry[source] as ArtistCapability).artistDetail(artist, 1, 50)
                check(detail.summary.id == artist.id)
                artist.name to detail.tracks.first()
            } else {
                val search = engine.searchPlaylists(query, setOf(source), pageSizePerProvider = 20)
                val playlist = search.items.first().raw
                val reader = registry[source] as PlaylistCapability
                val detail = reader.playlistDetail(playlist, 1, 50)
                check(detail.summary.id == playlist.id)
                if (detail.hasMore == true) {
                    val next = reader.playlistDetail(playlist, 2, 50)
                    check(next.tracks.isNotEmpty() && next.tracks.map { it.id } != detail.tracks.map { it.id })
                }
                playlist.title to detail.tracks.first()
            }
        }
        check(firstTrack.id.sourceId == source && firstTrack.title.isNotBlank())
        test.runOnMainSync {
            MeloXSettingsPreferences.setBoolean(context, "onboarding_completed", true)
            MeloXSettingsPreferences.setBoolean(context, "appearance_picker_completed", true)
            MeloXRemoteConfigConsent.reject(context)
            MusicProviderSelectionStore.setUnifiedEnabled(context, false)
            MusicProviderSelectionStore.setSelectedSource(context, platform)
        }
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val monitor = test.addMonitor(MainActivity::class.java.name, null, false)
        val activity = try {
            context.startActivity(intent)
            checkNotNull(test.waitForMonitorWithTimeout(monitor, 75_000L)) { "MainActivity did not start" }
        } finally {
            test.removeMonitor(monitor)
        }
        try {
            test.runOnMainSync { MeloXSearchLaunchBus.post(query, kind) }
            val started = SystemClock.elapsedRealtime()
            await("clickable search result") {
                var node = findText(test.uiAutomation.rootInActiveWindow, title)
                while (node != null) {
                    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@await true
                    node = node.parent
                }
                false
            }
            await("first track in collection detail") {
                findText(test.uiAutomation.rootInActiveWindow, firstTrack.title) != null
            }
            Log.i("PublicCatalogQA", "PASS source=${source.value} kind=$kind viewMs=" + (SystemClock.elapsedRealtime() - started))
        } finally {
            test.runOnMainSync { activity.finish() }
        }
    }

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 60_000L
        while (SystemClock.elapsedRealtime() < end) {
            if (ready()) return
            Thread.sleep(180L)
        }
        error("Timed out waiting for $label")
    }

    private fun findText(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        node ?: return null
        if (node.isVisibleToUser && !node.isEditable && node.text?.toString() == text) return node
        for (i in 0 until node.childCount) findText(node.getChild(i), text)?.let { return it }
        return null
    }
}
