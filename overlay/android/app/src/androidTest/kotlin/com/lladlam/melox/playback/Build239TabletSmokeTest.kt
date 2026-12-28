package com.lladlam.melox.playback

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.remoteconfig.MeloXRemoteConfigConsent
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class Build239TabletSmokeTest {
    private val device: Instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = device.targetContext.also {
        check(it.packageName == "io.github.stdinin.melosnow.deviceqa")
    }

    @Test fun tabletBrowsesOfflineAndKeepsTheMediaSessionAcrossRotation() {
        val automation = device.uiAutomation
        val fixture = File.createTempFile("melosnow-rotation-", ".wav", context.cacheDir)
        writeSilentWav(fixture)
        val libraryTrack = MusicTrack(
            MusicResourceId(MusicSource.Local, "qa-rotation-fixture"),
            "Tablet rotation fixture",
            listOf(MusicArtistRef(name = "Synthetic")),
            durationMs = 40_000L,
        )
        val previousFavorites = MeloXUnifiedFavorites.enabled(context)
        var controller: MediaController? = null
        try {
            // Seed a disposable, offline profile after onboarding. No real accounts are used.
            MeloXSettingsPreferences.setBoolean(context, "onboarding_completed", true)
            MeloXSettingsPreferences.setBoolean(context, "appearance_picker_completed", true)
            MeloXRemoteConfigConsent.reject(context)
            runBlocking { MeloXUnifiedFavorites.initialize(context, emptySet()) }
            MeloXUnifiedFavorites.set(context, libraryTrack, true)
            assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            device.startActivitySync(
                Intent().setComponent(ComponentName(context.packageName, "com.lladlam.melox.MainActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            await("landscape") { context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }

            // The offline views and the local playlist exercise the existing navigation.
            tap("Explore", "Discover", "发现")
            tap("Search", "搜索")
            await("search field") { find(automation.rootInActiveWindow) { it.isEditable } != null }
            android.util.Log.i("Build239TabletSmoke", "Explore and search navigation exercised")
            tap("Library", "资料库")
            tap("我喜欢")
            await("synthetic song visible in local playlist") {
                find(automation.rootInActiveWindow) {
                    it.text?.contains(libraryTrack.title) == true ||
                        it.contentDescription?.contains(libraryTrack.title) == true
                } != null
            }

            android.util.Log.i("Build239TabletSmoke", "Seeded local playlist detail was rendered")

            lateinit var future: ListenableFuture<MediaController>
            device.runOnMainSync {
                future = MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, MeloXPlaybackService::class.java)),
                ).buildAsync()
            }
            val active = future.get(20, TimeUnit.SECONDS)
            controller = active
            device.runOnMainSync {
                active.setMediaItems(listOf("qa-rotation-1", "qa-rotation-2").map { id ->
                    MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(fixture))
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(libraryTrack.title).build()).build()
                }, 0, 2_000)
                active.prepare()
                active.play()
            }
            awaitPlayer(active, "first item playing at the seek position") {
                isPlaying && currentMediaItem?.mediaId == "qa-rotation-1" && currentPosition >= 2_000L
            }
            val before = playerValue(active) { currentPosition }
            assertTrue(automation.setRotation(UiAutomation.ROTATION_FREEZE_0))
            await("portrait") { context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT }
            awaitPlayer(active, "same item and position after rotation") {
                isPlaying && mediaItemCount == 2 && currentMediaItem?.mediaId == "qa-rotation-1" &&
                    currentPosition >= before
            }
            device.runOnMainSync { active.seekToNextMediaItem() }
            awaitPlayer(active, "next item") { isPlaying && currentMediaItem?.mediaId == "qa-rotation-2" }
            assertEquals(2, playerValue(active) { mediaItemCount })
            android.util.Log.i("Build239TabletSmoke", "Playback position, queue, and next track survived rotation")
        } finally {
            device.runOnMainSync {
                controller?.let {
                    it.pause()
                    it.clearMediaItems()
                    it.release()
                }
            }
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
            MeloXUnifiedFavorites.remove(context, libraryTrack)
            MeloXUnifiedFavorites.setEnabled(context, previousFavorites)
            fixture.delete()
        }
    }

    private fun tap(vararg labels: String) {
        await("tap ${labels.joinToString("/")}") {
            var node = find(device.uiAutomation.rootInActiveWindow) {
                it.isVisibleToUser && labels.any { label ->
                    it.text?.toString() == label || it.contentDescription?.toString() == label
                }
            }
            while (node != null) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return@await true
                node = node.parent
            }
            false
        }
    }

    private fun find(node: AccessibilityNodeInfo?, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (node == null || node.packageName?.toString() != context.packageName) return null
        if (predicate(node)) return node
        for (index in 0 until node.childCount) {
            find(node.getChild(index), predicate)?.let { return it }
        }
        return null
    }

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("Timed out waiting for $label")
    }

    private fun awaitPlayer(player: MediaController, label: String, condition: MediaController.() -> Boolean) =
        await(label) {
            playerValue(player) {
                playerError?.let { throw it }
                condition()
            }
        }

    private fun <T> playerValue(player: MediaController, query: MediaController.() -> T): T {
        val result = java.util.concurrent.FutureTask { player.query() }
        device.runOnMainSync(result)
        return result.get()
    }

    private fun writeSilentWav(file: File) {
        val rate = 16_000
        val dataSize = rate * 2 * 40
        val bytes = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
        bytes.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bytes.put("data".toByteArray()).putInt(dataSize)
        file.writeBytes(bytes.array())
    }
}
