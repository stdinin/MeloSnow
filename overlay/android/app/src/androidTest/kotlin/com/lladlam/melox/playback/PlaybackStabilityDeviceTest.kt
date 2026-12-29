package com.lladlam.melox.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.music.provider.ThirdPartyMusicSourceConsentStore
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import com.lladlam.melox.lan.MeloXCastAudioTap
import com.lladlam.melox.ui.player.MeloXPlaybackUiState
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackStabilityDeviceTest {
    private val test get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = test.targetContext.also {
        check(it.packageName == "io.github.stdinin.melosnow.deviceqa")
    }

    @Test fun recoversHttpStallAndLxFailureWhilePreservingPlaybackAndQueue() {
        val port = InstrumentationRegistry.getArguments().getString("playbackFixturePort")?.toIntOrNull()
            ?: error("Run with the loopback fixture and playbackFixturePort instrumentation argument")
        require(port in 1024..65535)
        check(LxUserSourceStore.list(context).isEmpty()) { "Start from a clean QA profile" }
        check(!ThirdPartyMusicSourceConsentStore.enabled(context))
        check(!ThirdPartyMusicSourceConsentStore.membershipFallbackOnly(context))
        await("validated network") { MeloXNetworkAvailability.isOnline(context) }
        val origin = "http://127.0.0.1:$port"
        val ui = onMain { MeloXPlaybackUiState(context) }
        val pcmBuffers = AtomicLong()
        val pcmTap: (ByteArray) -> Unit = { pcm ->
            if (pcm.any { it.toInt() != 0 }) pcmBuffers.incrementAndGet()
        }
        val sources = mutableListOf<String>()
        var controller: MediaController? = null
        try {
            onMain { MeloXCastAudioTap.attach(pcmTap) }
            val active = connect()
            controller = active
            val power = checkNotNull(context.getSystemService(PowerManager::class.java))
            onMain {
                ui.bind(active)
                active.setMediaItems(listOf(
                    item("stall-fixture", Uri.parse("$origin/stall.wav")),
                    item("soak-fixture", Uri.parse("$origin/soak.wav")),
                ))
                active.prepare()
                active.play()
            }
            await("nonzero PCM from the first HTTP response") {
                active.isPlaying && active.currentPosition >= 500 && pcmBuffers.get() > 0
            }
            await("midstream buffering with play intent and a frozen lyric clock", 15_000L) {
                ui.refreshProgress()
                active.playbackState == Player.STATE_BUFFERING && active.currentPosition >= 1_000 &&
                    ui.isPlaying && !ui.lyricsClockRunning
            }
            val stalled = onMain { active.currentPosition }
            val duringBuffering = pcmBuffers.get()
            await("HTTP response reopened at the stalled playback position", 30_000L) {
                ui.refreshProgress()
                active.isPlaying && active.currentMediaItem?.mediaId == "stall-fixture" &&
                    active.mediaItemCount == 2 && active.currentPosition in (stalled - 250)..(stalled + 4_000) &&
                    ui.lyricsClockRunning && pcmBuffers.get() > duringBuffering
            }
            Log.i(TAG, "PASS real HTTP buffering, lyric clock, reopened audio and preserved queue; stalledMs=$stalled")

            ThirdPartyMusicSourceConsentStore.accept(context)
            sources += install("QA expired", "{ url: '$origin/expired-' + ++requests + '.wav' }")
            sources += install("QA backup", """{
                url: '$origin/backup.wav',
                headers: {'User-Agent': 'MeloSnow QA backup', 'Referer': '$origin/fixture'}
            }""")
            val syntheticId = Long.MAX_VALUE
            val lxItem = item("lx-fixture", NeteasePlaybackResolver.uriForSong(
                syntheticId, MusicQuality.Standard, title = "Synthetic LX tone", artist = "MeloSnow QA",
            ))
            val beforeSwitch = pcmBuffers.get()
            onMain {
                active.setMediaItems(listOf(lxItem, item("soak-fixture", Uri.parse("$origin/soak.wav"))), 0, 2_000)
                active.prepare()
                active.play()
            }
            await("LX switches to the next source with the same position and nonzero PCM", 35_000L) {
                active.isPlaying && active.currentMediaItem?.mediaId == "lx-fixture" &&
                    active.currentPosition in 1_950..6_000 && active.mediaItemCount == 2 && pcmBuffers.get() > beforeSwitch
            }
            Log.i(TAG, "PASS LX fallback, 2s start position, nonzero PCM and unchanged queue")

            onMain {
                repeat(24) { index -> active.seekTo(index % 2, 1_000L + index * 40) }
                active.seekTo(1, 4_000)
            }
            await("new item still owns playback after rapid switching") {
                active.isPlaying && active.currentMediaItem?.mediaId == "soak-fixture" && active.currentPosition >= 4_000
            }
            shell("input keyevent KEYCODE_HOME")
            val backgroundStart = onMain { active.currentPosition }
            await("background playback advances") { active.isPlaying && active.currentPosition >= backgroundStart + 500 }
            shell("input keyevent KEYCODE_SLEEP")
            await("screen off") { !power.isInteractive }
            check(shell("dumpsys activity services ${context.packageName}").contains("isForeground=true"))
            val durationMs = 180_000L
            val started = SystemClock.elapsedRealtime()
            var previousPosition = onMain { active.currentPosition }
            var previousPcm = pcmBuffers.get()
            while (SystemClock.elapsedRealtime() - started < durationMs) {
                Thread.sleep(5_000)
                val position = onMain {
                    active.playerError?.let { throw it }
                    check(active.isPlaying && active.currentMediaItem?.mediaId == "soak-fixture")
                    active.currentPosition
                }
                val rendered = pcmBuffers.get()
                check(position > previousPosition && rendered > previousPcm && !power.isInteractive) {
                    "Screen-off playback stopped at $position ms (previously $previousPosition ms)"
                }
                previousPosition = position
                previousPcm = rendered
            }
            Log.i(TAG, "PASS rapid switching, background playback and 180s screen-off PCM playback")
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            onMain {
                ui.unbind(releaseController = false)
                controller?.let { player ->
                    player.pause()
                    player.clearMediaItems()
                    player.release()
                }
                MeloXCastAudioTap.detach(pcmTap)
            }
            sources.forEach { LxUserSourceStore.remove(context, it) }
            ThirdPartyMusicSourceConsentStore.reject(context)
        }
    }

    private fun connect(): MediaController {
        val future: ListenableFuture<MediaController> = onMain {
            MediaController.Builder(context, SessionToken(context, ComponentName(context, MeloXPlaybackService::class.java)))
                .buildAsync()
        }
        return future.get(20, TimeUnit.SECONDS)
    }

    private fun install(name: String, result: String): String = LxUserSourceStore.import(context, """
        /**
         * @name $name
         * @version 1
         */
        var requests = 0;
        lx.on('request', () => ($result));
        lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } });
    """.trimIndent()).id

    private fun item(id: String, uri: Uri): MediaItem = MediaItem.Builder().setMediaId(id).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).build()).build()

    private fun <T> onMain(action: () -> T): T {
        val task = FutureTask { action() }
        test.runOnMainSync(task)
        return task.get()
    }

    private fun await(label: String, timeoutMs: Long = 20_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return
            Thread.sleep(100)
        }
        error("Timed out waiting for $label")
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private companion object {
        const val TAG = "PlaybackStabilityQA"
    }
}
