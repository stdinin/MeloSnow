package com.lladlam.melox.playback

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.media.AudioManager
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
import com.lladlam.melox.MainActivity
import com.lladlam.melox.core.remoteconfig.MeloXRemoteConfigConsent
import com.lladlam.melox.lan.MeloXCastAudioTap
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Test

/** Run one scenario in each new instrumentation process to exercise the real MediaSession cold start. */
@androidx.annotation.OptIn(UnstableApi::class)
class ColdStartPlaybackDeviceTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val pcm = PcmProbe()
    private val power by lazy { checkNotNull(context.getSystemService(PowerManager::class.java)) }
    private val activityIntent get() = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    @Test fun measuresFirstPcmAndPlaybackAcrossVisibilityChanges() {
        check(context.packageName == "io.github.stdinin.melosnow.deviceqa")
        val args = InstrumentationRegistry.getArguments()
        val scenario = Scenario.valueOf((args.getString("playbackColdStartScenario") ?: "foreground").uppercase(Locale.ROOT))
        val tone = File.createTempFile("cold-start-", ".wav", context.cacheDir)
        val previousAllowOtherApps = MeloXSettingsPreferences.boolean(context, ALLOW_OTHER_APPS, false)
        var activity: Activity? = null
        var controller: MediaController? = null
        try {
            writeTone(tone)
            MeloXSettingsPreferences.setBoolean(context, ALLOW_OTHER_APPS, scenario == Scenario.COEXIST)
            MeloXSettingsPreferences.setBoolean(context, "onboarding_completed", true)
            MeloXSettingsPreferences.setBoolean(context, "appearance_picker_completed", true)
            MeloXRemoteConfigConsent.reject(context)
            onMain { MeloXCastAudioTap.attach(pcm.tap) }
            if (scenario == Scenario.BACKGROUND) {
                shell("input keyevent KEYCODE_HOME")
            } else {
                val visible = test.startActivitySync(activityIntent)
                activity = visible
                await("foreground activity") { visible.hasWindowFocus() }
            }

            val sessionToken = SessionToken(context, ComponentName(context, MeloXPlaybackService::class.java))
            val future = onMain { MediaController.Builder(context, sessionToken).buildAsync() }
            val active = future.get(15, TimeUnit.SECONDS)
            controller = active
            val startedAt = onMain {
                active.addListener(logTransitions(active))
                val started = SystemClock.elapsedRealtime()
                active.setMediaItem(MediaItem.Builder().setMediaId(TONE_ID).setUri(Uri.fromFile(tone))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle("Cold start QA tone").build()).build())
                active.prepare()
                active.play()
                started
            }
            val started = waitUntil(if (scenario == Scenario.BACKGROUND) 7_000 else 15_000) {
                active.playerError?.let { throw it }
                active.isPlaying && active.currentMediaItem?.mediaId == TONE_ID &&
                    active.currentPosition >= 250 && pcm.firstAt.get() >= startedAt
            }
            logSystemAudio()
            if (scenario == Scenario.BACKGROUND && !started) {
                Log.i(TAG, "OBSERVED scenario=background outcome=no_first_pcm ${onMain { describe(active) }}")
                return
            }
            check(started) { "First PCM timed out: ${onMain { describe(active) }}" }
            Log.i(TAG, "PASS scenario=${scenario.name.lowercase(Locale.ROOT)} firstPcmMs=${pcm.firstAt.get() - startedAt}")

            when (scenario) {
                Scenario.RETURN -> {
                    val visible = checkNotNull(activity)
                    shell("input keyevent KEYCODE_HOME")
                    await("left activity") { !visible.hasWindowFocus() }
                    assertAudioAdvances(active, "home")
                    context.startActivity(activityIntent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                    await("returned activity") { visible.hasWindowFocus() }
                    assertAudioAdvances(active, "return")
                }
                Scenario.WAKE -> {
                    shell("input keyevent KEYCODE_SLEEP")
                    await("screen off") { !power.isInteractive }
                    assertAudioAdvances(active, "screen-off")
                    wakeScreen()
                    await("screen awake") { power.isInteractive }
                    assertAudioAdvances(active, "wake")
                }
                Scenario.FOREGROUND, Scenario.BACKGROUND, Scenario.COEXIST -> Unit
            }
        } finally {
            onMain {
                controller?.let {
                    it.pause()
                    it.clearMediaItems()
                    it.release()
                }
                MeloXCastAudioTap.detach(pcm.tap)
                activity?.finish()
            }
            if (!power.isInteractive) wakeScreen()
            MeloXSettingsPreferences.setBoolean(context, ALLOW_OTHER_APPS, previousAllowOtherApps)
            tone.delete()
        }
    }

    private fun logTransitions(active: MediaController) = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED, Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYER_ERROR)) {
                Log.i(TAG, "state ${describe(active)}")
            }
        }
    }

    private fun describe(active: MediaController): String =
        "playbackState=${active.playbackState} playWhenReady=${active.playWhenReady} " +
            "suppression=${active.playbackSuppressionReason} playing=${active.isPlaying} " +
            "positionMs=${active.currentPosition} volume=${active.volume} pcmBuffers=${pcm.buffers.get()} " +
            "playerError=${active.playerError?.errorCodeName}"

    private fun assertAudioAdvances(active: MediaController, phase: String) {
        val position = onMain { active.currentPosition }
        val buffers = pcm.buffers.get()
        await("audio advances after $phase") {
            active.playerError?.let { throw it }
            active.isPlaying && active.currentMediaItem?.mediaId == TONE_ID &&
                active.currentPosition >= position + 300 && pcm.buffers.get() > buffers
        }
        Log.i(TAG, "PASS phase=$phase ${onMain { describe(active) }}")
    }

    private fun logSystemAudio() {
        val manager = checkNotNull(context.getSystemService(AudioManager::class.java))
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString { "${it.id}:${it.type}" }
        Log.i(TAG, "musicActive=${manager.isMusicActive} availableOutputIdTypes=$outputs")
        shell("dumpsys audio").lineSequence().filter { context.packageName in it }.toList()
            .takeLast(12).forEach { Log.i(TAG, "audioSystem ${it.trim()}") }
        shell("dumpsys media.audio_policy").lineSequence().filter { "AUDIO_DEVICE_OUT_" in it }
            .take(16).forEach { Log.i(TAG, "audioPolicy ${it.trim()}") }
    }

    private fun wakeScreen() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    private fun await(label: String, condition: () -> Boolean) {
        check(waitUntil(8_000, condition)) { "Timed out waiting for $label" }
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun <T> onMain(action: () -> T): T {
        val task = FutureTask { action() }
        test.runOnMainSync(task)
        return task.get()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun writeTone(file: File) {
        val rate = 16_000
        val seconds = 30
        val dataBytes = rate * 2 * seconds
        val wav = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        wav.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray())
        wav.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        wav.put("data".toByteArray()).putInt(dataBytes)
        val waveSecond = ShortArray(rate) { (2_500 * sin(2 * PI * 440 * it / rate)).toInt().toShort() }
        repeat(seconds) { waveSecond.forEach { wav.putShort(it) } }
        file.writeBytes(wav.array())
    }

    private class PcmProbe {
        val firstAt = AtomicLong(-1)
        val buffers = AtomicLong()
        val tap: (ByteArray) -> Unit = { data ->
            if (data.any { it != 0.toByte() }) {
                firstAt.compareAndSet(-1, SystemClock.elapsedRealtime())
                buffers.incrementAndGet()
            }
        }
    }

    private enum class Scenario { FOREGROUND, RETURN, WAKE, BACKGROUND, COEXIST }

    private companion object {
        const val TAG = "ColdStartPlaybackQA"
        const val TONE_ID = "cold-start-tone"
        const val ALLOW_OTHER_APPS = "playback_allow_other_apps"
    }
}
