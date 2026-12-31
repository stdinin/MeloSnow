package com.lladlam.melox.playback

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore
import com.lladlam.melox.core.network.MeloXHttpClient
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import com.lladlam.melox.core.remoteconfig.MeloXRemoteConfigConsent
import com.lladlam.melox.lan.MeloXCastAudioTap
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Request
import org.junit.Test

/** Real service, HTTP transport, and disposable profile. Sources and audio are synthetic. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackRecoveryEdgeDeviceTest {
    private val test get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = test.targetContext.also {
        check(it.packageName == "io.github.stdinin.melosnow.deviceqa")
    }

    @Test fun reconnectsAfterPartialHttpBodyEnds() = scenario {
        start(listOf(item("partial-http", "drop.wav")))
        await("initial audio") { state().let { it.playing && it.position >= 500 && pcmBuffers.get() > 0 } }
        try {
            request("release-drop")
            await("second HTTP request and stalled playback") {
                state().let { it.state == Player.STATE_BUFFERING && it.position > 2_000 } &&
                    events().count { it.path == "drop.wav" } >= 2
            }
            val stalled = state().position
            val pcmAtStall = pcmBuffers.get()
            val started = SystemClock.elapsedRealtime()
            request("release-drop-resume")
            var recoveredPosition = 0L
            await("resumed PCM at the saved position") {
                val current = state()
                val resumed = current.playing && current.id == "partial-http" &&
                    current.position in (stalled - 250)..(stalled + 2_500) && pcmBuffers.get() > pcmAtStall
                if (resumed) recoveredPosition = current.position
                resumed
            }
            check(events().any { it.path == "drop.wav" && it.range > 0L }) { "No resumed HTTP range request" }
            Log.i(TAG, "PASS socket EOF resume elapsedMs=${SystemClock.elapsedRealtime() - started} " +
                "stalledMs=$stalled resumedMs=$recoveredPosition offsetMs=${recoveredPosition - stalled}")
        } finally {
            request("release-drop")
            request("release-drop-resume")
        }
    }

    @Test fun stopsAfterExpiredPrimaryAndBackupExhaustTheBudget() = scenario {
        registerSources("backup-gone.wav")
        val before = pcmBuffers.get()
        val started = SystemClock.elapsedRealtime()
        start(listOf(lxItem()), position = 2_000)
        val expected = listOf("gone-1.wav", "gone-2.wav", "backup-gone.wav")
        await("two primary links and the backup to fail", 25_000L) {
            val current = state()
            events().size >= expected.size && current.state == Player.STATE_IDLE && current.error != null
        }
        val terminal = state()
        check(events().map { it.path } == expected) { "Unexpected recovery order or count: ${events()}" }
        Thread.sleep(3_000L)
        val settled = state()
        check(events().map { it.path } == expected && settled.state == Player.STATE_IDLE &&
            !settled.playing && settled.id == "edge-lx" && settled.count == 1 && pcmBuffers.get() == before) {
            "Exhausted recovery resumed unexpectedly: $settled, ${events()}"
        }
        Log.i(TAG, "PASS LX exhaustion elapsedMs=${SystemClock.elapsedRealtime() - started - 3_000} " +
            "attempts=${expected.size} terminalError=${terminal.error}")
    }

    @Test fun switchingAndSeekingDuringFallbackLeavesTheNewItemInControl() = scenario {
        registerSources("delayed.wav")
        start(listOf(lxItem(), item("edge-next", "next.wav")), position = 2_000)
        try {
            await("delayed LX response requested", 25_000L) {
                events().any { it.path == "delayed.wav" } && state().id == "edge-lx"
            }
            val started = SystemClock.elapsedRealtime()
            onMain { player.seekToNextMediaItem() }
            await("explicit next item selection") { state().id == "edge-next" }
            onMain { player.seekTo(6_000) }
            await("explicit seek accepted") { state().position >= 5_750L }
            val beforePcm = pcmBuffers.get()
            request("release-delayed")
            await("next item at the manually requested position") {
                state().let { it.id == "edge-next" && it.playing && it.position in 5_750..9_000 } &&
                    pcmBuffers.get() > beforePcm
            }
            val resumedAt = state().position
            val elapsed = SystemClock.elapsedRealtime() - started
            val oldRequests = events().filterNot { it.path == "next.wav" }
            check(oldRequests.map { it.path } == listOf("gone-1.wav", "gone-2.wav", "delayed.wav")) {
                "Unexpected recovery order: $oldRequests"
            }
            val observeUntil = SystemClock.elapsedRealtime() + 3_000L
            while (SystemClock.elapsedRealtime() < observeUntil) {
                val current = state()
                check(current.id == "edge-next" && current.count == 2 && current.error == null &&
                    current.position >= resumedAt - 250) { "Old fallback interrupted the current item: $current" }
                Thread.sleep(150L)
            }
            check(events().filterNot { it.path == "next.wav" } == oldRequests) {
                "Old fallback resumed after the queue moved: ${events()}"
            }
            Log.i(TAG, "PASS delayed LX failure did not hijack next/seek elapsedMs=$elapsed resumedMs=$resumedAt")
        } finally {
            request("release-delayed")
        }
    }

    @Test fun slowPreferredResolverDoesNotBlockPlayableBackup() = scenario {
        registerSlowResolver()
        val started = SystemClock.elapsedRealtime()
        try {
            start(listOf(lxItem()))
            await("backup PCM before the preferred resolver timeout", 5_500L) {
                state().let { it.playing && it.position > 0 && pcmBuffers.get() > 0 }
            }
            check(events().map { it.path } == listOf("delayed.wav", "next.wav"))
            Log.i(TAG, "PASS slow LX resolver backup elapsedMs=${SystemClock.elapsedRealtime() - started}")
        } finally {
            request("release-delayed")
        }
    }

    private fun scenario(run: Scenario.() -> Unit) {
        val port = InstrumentationRegistry.getArguments().getString("playbackFixturePort")?.toIntOrNull()
            ?: error("Run with the loopback playback fixture and playbackFixturePort argument")
        require(port in 1024..65535)
        check(LxUserSourceStore.list(context).isEmpty()) { "Start from a clean deviceqa profile" }
        check(!ThirdPartyMusicSourceConsentStore.enabled(context))
        check(!ThirdPartyMusicSourceConsentStore.membershipFallbackOnly(context))
        val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
        val pcmBuffers = AtomicLong()
        val tap: (ByteArray) -> Unit = { bytes -> if (bytes.any { it.toInt() != 0 }) pcmBuffers.incrementAndGet() }
        val sources = mutableListOf<String>()
        var controller: MediaController? = null
        onMain {
            MeloXSettingsPreferences.setBoolean(context, "onboarding_completed", true)
            MeloXSettingsPreferences.setBoolean(context, "appearance_picker_completed", true)
            MeloXRemoteConfigConsent.reject(context)
            MeloXCastAudioTap.attach(tap)
        }
        try {
            // Bring a real activity to the top before requesting audio focus on Android 15.
            val activity = test.startActivitySync(Intent(context, PlaybackQaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                await("foreground activity") { onMain { activity.hasWindowFocus() } }
                await("validated network") { MeloXNetworkAvailability.isOnline(context) }
                val future = onMain {
                    MediaController.Builder(context, SessionToken(context, ComponentName(context, MeloXPlaybackService::class.java)))
                        .buildAsync()
                }
                val active = future.get(15, TimeUnit.SECONDS)
                controller = active
                Scenario("http://127.0.0.1:$port/edge/$nonce", active, pcmBuffers, sources).run()
            } finally {
                onMain {
                    controller?.let {
                        it.pause()
                        it.clearMediaItems()
                        it.release()
                    }
                    activity.finish()
                }
            }
        } finally {
            onMain { MeloXCastAudioTap.detach(tap) }
            sources.forEach { LxUserSourceStore.remove(context, it) }
            ThirdPartyMusicSourceConsentStore.reject(context)
        }
    }

    private inner class Scenario(
        private val origin: String,
        val player: MediaController,
        val pcmBuffers: AtomicLong,
        private val sources: MutableList<String>,
    ) {
        fun registerSources(backup: String) {
            ThirdPartyMusicSourceConsentStore.accept(context)
            sources += install("QA primary", "'$origin/gone-' + ++requests + '.wav'")
            sources += install("QA backup", "'$origin/$backup'")
        }

        fun registerSlowResolver() {
            ThirdPartyMusicSourceConsentStore.accept(context)
            sources += LxUserSourceStore.import(context, """
                /**
                 * @name QA preferred
                 * @version 1
                 */
                lx.on('request', () => new Promise(resolve => {
                    lx.request('$origin/delayed.wav', { method: 'get' }, () => resolve(null));
                }));
                lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } });
            """.trimIndent()).id
            sources += install("QA backup", "'$origin/next.wav'")
        }

        private fun install(name: String, fixtureUrl: String): String = LxUserSourceStore.import(context, """
            /**
             * @name $name
             * @version 1
             */
            var requests = 0;
            lx.on('request', () => ({ url: $fixtureUrl }));
            lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } });
        """.trimIndent()).id

        fun lxItem(): MediaItem = item("edge-lx", NeteasePlaybackResolver.uriForSong(
            Long.MAX_VALUE, MusicQuality.Standard, title = "Synthetic LX edge fixture", artist = "MeloSnow QA",
        ))

        fun item(id: String, path: String): MediaItem = item(id, Uri.parse("$origin/$path"))

        private fun item(id: String, uri: Uri): MediaItem = MediaItem.Builder().setMediaId(id).setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(id).build()).build()

        fun start(items: List<MediaItem>, position: Long = 0L) = onMain {
            player.setMediaItems(items, 0, position)
            player.prepare()
            player.play()
        }

        fun state() = onMain { Snapshot(
            player.currentMediaItem?.mediaId, player.mediaItemCount, player.playbackState,
            player.isPlaying, player.currentPosition, player.playerError?.errorCode,
        ) }

        fun request(path: String): String = MeloXHttpClient.thirdPartyAndMedia.newCall(
            Request.Builder().url("$origin/$path").build(),
        ).execute().use { response ->
            check(response.isSuccessful) { "Fixture control request $path failed: ${response.code}" }
            response.body.string()
        }

        fun events(): List<HttpEvent> = request("events").lineSequence().filter(String::isNotBlank).map { line ->
            val (path, range) = line.split('\t')
            HttpEvent(path, range.toLong())
        }.toList()
    }

    private data class Snapshot(
        val id: String?, val count: Int, val state: Int, val playing: Boolean, val position: Long, val error: Int?,
    )

    private data class HttpEvent(val path: String, val range: Long)

    private fun await(label: String, timeoutMs: Long = 15_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(100L)
        }
        error("Timed out waiting for $label")
    }

    private fun <T> onMain(action: () -> T): T {
        val task = FutureTask { action() }
        test.runOnMainSync(task)
        return task.get()
    }

    private companion object { const val TAG = "PlaybackRecoveryEdgeQA" }
}
