package com.lladlam.melox.playback

import android.app.Instrumentation
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.platform.app.InstrumentationRegistry
import com.lladlam.melox.core.audio.NeteasePlaybackSource
import com.lladlam.melox.core.audio.MusicQuality
import com.lladlam.melox.core.provider.lxuser.LxUserSourceStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class LxPlaybackDeviceTest {
    private val device get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = device.targetContext.also {
        check(it.packageName == "io.github.stdinin.melosnow.deviceqa")
    }

    @Test fun realResolverUsesLocalFirstAndInvalidatesLxResultsWhenSourcesChange() {
        val context = app
        check(LxUserSourceStore.list(context).isEmpty()) { "Use a clean QA profile with no other LX sources." }
        val imported = mutableListOf<String>()
        fun install(name: String, version: Int, action: String): String =
            LxUserSourceStore.import(context, """
                /**
                 * @name $name
                 * @version $version
                 */
                lx.on("request", $action)
                lx.send("inited", { sources: { wy: {
                    type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k"]
                } } })
            """.trimIndent()).id.also { imported += it }

        var local: Uri? = Uri.fromFile(File(context.cacheDir, "qa-local.wav"))
        var consent = false
        val resolver = NeteasePlaybackResolver(
            localSourceProvider = { local },
            thirdPartySourcesEnabled = { consent },
            lxUserPlayback = LxUserPlaybackResolver(context) { consent },
            resolveNativeSource = { _, quality -> fixturePlayback("native", quality) },
        )
        val request = DataSpec.Builder()
            .setUri(NeteasePlaybackResolver.uriForSong(1, MusicQuality.Standard))
            .setPosition(128)
            .setHttpRequestHeaders(mapOf("Cookie" to "synthetic=private", "Authorization" to "synthetic"))
            .build()
        try {
            assertEquals(local, resolver.resolveDataSpec(request).uri)
            local = null
            assertEquals("https://example.invalid/native.wav", resolver.resolveDataSpec(request).uri.toString())
            consent = true
            install("QA malformed", 1, "() => ({ url: 'file:///qa-invalid.wav' })")
            val first = install("QA old", 1, """() => ({
                url: 'https://example.invalid/qa-v1.wav',
                headers: {'User-Agent': 'QA Fixture', 'Cookie': 'synthetic=untrusted'}
            })""")
            val initial = resolver.resolveDataSpec(request)
            assertEquals("https://example.invalid/qa-v1.wav", initial.uri.toString())
            assertEquals(mapOf("user-agent" to "QA Fixture"), initial.httpRequestHeaders)
            assertEquals(128L, initial.position)
            assertEquals(initial.key, resolver.resolveDataSpec(request).key)

            // An enabled -> disabled -> enabled transition must not restore the
            // previous link/cache generation even when the same script ID returns.
            LxUserSourceStore.setEnabled(context, first, false)
            assertEquals("https://example.invalid/native.wav", resolver.resolveDataSpec(request).uri.toString())
            LxUserSourceStore.setEnabled(context, first, true)
            val reenabled = resolver.resolveDataSpec(request)
            assertEquals(initial.uri, reenabled.uri)
            assertNotEquals(initial.key, reenabled.key)
            assertEquals(reenabled.key, resolver.resolveDataSpec(request).key)

            val replacement = install("QA new", 2, "() => 'https://example.invalid/qa-v2.wav'")
            LxUserSourceStore.move(context, replacement, -1)
            val newer = resolver.resolveDataSpec(request)
            assertEquals("https://example.invalid/qa-v2.wav", newer.uri.toString())
            assertNotEquals(initial.key, newer.key)
            LxUserSourceStore.setEnabled(context, replacement, false)
            assertEquals(initial.uri, resolver.resolveDataSpec(request).uri)
            LxUserSourceStore.remove(context, first)
            assertEquals("https://example.invalid/native.wav", resolver.resolveDataSpec(request).uri.toString())
        } finally {
            imported.forEach { LxUserSourceStore.remove(context, it) }
        }
    }

    @Test fun preparesAlternateWithoutReplacingTheCurrentAddressUntilRecoveryCommits() {
        val context = app
        check(LxUserSourceStore.list(context).isEmpty())
        val script = LxUserSourceStore.import(context, """
            /**
             * @name QA recovery warmup
             * @version 1
             */
            let calls = 0;
            lx.on("request", () => 'https://qa.invalid/take-' + (++calls) + '.wav');
            lx.send("inited", { sources: { wy: {
                type: "music", actions: ["musicUrl"], qualitys: ["128k"]
            } } });
        """.trimIndent())
        val resolver = NeteasePlaybackResolver(
            thirdPartySourcesEnabled = { true },
            lxUserPlayback = LxUserPlaybackResolver(context) { true },
            resolveNativeSource = { _, quality -> fixturePlayback("native", quality) },
        )
        val uri = NeteasePlaybackResolver.uriForSong(1, MusicQuality.Standard)
        val spec = DataSpec(uri)
        try {
            assertEquals("https://qa.invalid/take-1.wav", resolver.resolveDataSpec(spec).uri.toString())
            val backup = requireNotNull(resolver.lxRecovery.backup(uri.toString()))
            assertTrue(resolver.prepareLxRecovery(uri, backup.plan))
            assertEquals("https://qa.invalid/take-1.wav", resolver.resolveDataSpec(spec).uri.toString())
            assertEquals(LxStreamRecovery.Decision.Retry, resolver.lxRecovery.useBackup(uri.toString(), backup))
            assertEquals("https://qa.invalid/take-2.wav", resolver.resolveDataSpec(spec).uri.toString())
        } finally {
            LxUserSourceStore.remove(context, script.id)
        }
    }

    @Test fun media3PlaysSyntheticWavViaTheAppResolverAndSupportsQueueControls() {
        val context = app
        val wav = File.createTempFile("melosnow-playback-", ".wav", context.cacheDir)
        writeSilentPcm(wav)
        val resolver = NeteasePlaybackResolver(
            localSourceProvider = { Uri.fromFile(wav) },
            thirdPartySourcesEnabled = { false },
        )
        val source = ResolvingDataSource.Factory(DefaultDataSource.Factory(context), resolver)
        val instrumentation = device
        var active: ExoPlayer? = null
        try {
            onMain(instrumentation) {
                val player = ExoPlayer.Builder(context)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(source))
                    .build()
                active = player
                player.setMediaItems(listOf(item(1), item(2)))
                player.prepare()
                player.play()
            }
            val player = checkNotNull(active)
            await(instrumentation, player) { isPlaying && currentMediaItem?.mediaId == "1" }
            onMain(instrumentation) {
                player.pause()
                player.seekTo(2_000)
            }
            await(instrumentation, player) { !isPlaying && currentPosition in 1_900L..2_100L }
            onMain(instrumentation) { player.seekToNextMediaItem() }
            await(instrumentation, player) { currentMediaItem?.mediaId == "2" }
            onMain(instrumentation) { player.seekToPreviousMediaItem() }
            await(instrumentation, player) { currentMediaItem?.mediaId == "1" }

            onMain(instrumentation) {
                player.addMediaItem(item(3))
                player.moveMediaItem(2, 1)
                assertEquals("3", player.getMediaItemAt(1).mediaId)
                player.removeMediaItem(1)
                assertEquals(2, player.mediaItemCount)
                player.shuffleModeEnabled = true
                assertTrue(player.shuffleModeEnabled)
                player.shuffleModeEnabled = false
                player.repeatMode = Player.REPEAT_MODE_ONE
                assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)
                player.repeatMode = Player.REPEAT_MODE_ALL
                assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
                player.play()
            }
            await(instrumentation, player) { isPlaying }

            onMain(instrumentation) {
                repeat(24) { index ->
                    player.seekTo(index % 2, index * 100L)
                }
                player.seekTo(1, 2_400)
            }
            await(instrumentation, player) {
                isPlaying && currentMediaItem?.mediaId == "2" && currentPosition >= 2_350
            }

            val seconds = (InstrumentationRegistry.getArguments().getString("lxSoakSeconds") ?: "0").toInt()
            require(seconds in 0..1_800)
            if (seconds > 0) {
                val deadline = SystemClock.elapsedRealtime() + seconds * 1_000L
                while (SystemClock.elapsedRealtime() < deadline) {
                    await(instrumentation, player) { isPlaying }
                    Thread.sleep(1_000)
                }
                await(instrumentation, player) { isPlaying }
            }
        } finally {
            onMain(instrumentation) { active?.release() }
            wav.delete()
        }
    }

    @Test fun invalidatedLegacyRequestCannotRestoreAStaleUrl() {
        app // Require the isolated QA package before resolving anything.
        val started = java.util.concurrent.CountDownLatch(1)
        val finishOld = java.util.concurrent.CountDownLatch(1)
        val count = java.util.concurrent.atomic.AtomicInteger()
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val resolver = NeteasePlaybackResolver(thirdPartySourcesEnabled = { false }, resolveNativeSource = { _, quality ->
            if (count.incrementAndGet() == 1) {
                started.countDown()
                check(finishOld.await(5, java.util.concurrent.TimeUnit.SECONDS))
                fixturePlayback("stale", quality)
            } else fixturePlayback("fresh", quality)
        })
        val request = NeteasePlaybackResolver.uriForSong(1, MusicQuality.Standard)
        try {
            val old = executor.submit<Uri> { resolver.resolveSongUri(1, MusicQuality.Standard) }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
            resolver.invalidateMediaLink(request)
            val fresh = resolver.resolveSongUri(1, MusicQuality.Standard)
            assertEquals("https://example.invalid/fresh.wav", fresh.toString())
            finishOld.countDown()
            val error = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                old.get(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            assertTrue(error.cause is java.io.IOException)
            assertEquals(fresh, resolver.resolveSongUri(1, MusicQuality.Standard))
            assertEquals(2, count.get())
        } finally {
            finishOld.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun media3RestartsAtTheSamePositionWithAnotherLxScriptAfterTwoExpiredLinks() {
        val context = app
        check(LxUserSourceStore.list(context).isEmpty()) { "Use a clean QA profile with no other LX sources." }
        val installed = mutableListOf<String>()
        val wav = File.createTempFile("melosnow-lx-restore-", ".wav", context.cacheDir)
        writeSilentPcm(wav)
        val bytes = wav.readBytes()
        val requests = CopyOnWriteArrayList<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("qa.invalid", request.url.host)
            val path = request.url.encodedPath
            requests += path
            val expired = path.startsWith("/expired")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (expired) 410 else 200).message("fixture")
                .body((if (expired) ByteArray(0) else bytes).toResponseBody("audio/wav".toMediaType()))
                .build()
        }.build()
        fun install(name: String, handler: String) {
            val script = """
                /**
                 * @name $name
                 * @version 1
                 */
                var requests = 0;
                lx.on("request", $handler);
                lx.send("inited", { sources: { wy: {
                    type: "music", actions: ["musicUrl"], qualitys: ["128k"]
                } } });
            """.trimIndent()
            installed += LxUserSourceStore.import(context, script).id
        }
        val resolver = NeteasePlaybackResolver(
            thirdPartySourcesEnabled = { true },
            lxUserPlayback = LxUserPlaybackResolver(context) { true },
        )
        val first = item(111)
        val second = item(222)
        val uri = checkNotNull(first.localConfiguration?.uri).toString()
        val sources = ResolvingDataSource.Factory(OkHttpDataSource.Factory(http), resolver)
        val policy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                if (hasStaleLinkCause(info.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
        }
        var player: ExoPlayer? = null
        val errors = CopyOnWriteArrayList<Int>()
        try {
            install("杰翔 QA backup on retry", """({ info }) => {
                if (String(info.musicInfo.songmid) === '111' && ++requests > 1) {
                    return 'https://qa.invalid/backup.wav';
                }
                return Promise.reject(new Error('fixture song missing'));
            }""")
            install("QA expiring", """({ info }) => {
                if (String(info.musicInfo.songmid) !== '111') return Promise.reject(new Error('not found'));
                requests++;
                return 'https://qa.invalid/expired-' + requests + '.wav';
            }""")
            install("QA available", "() => ({ url: 'https://qa.invalid/good.wav', headers: { 'User-Agent': 'QA fixture' } })")
            onMain(device) {
                val active = ExoPlayer.Builder(context).setMediaSourceFactory(
                    DefaultMediaSourceFactory(sources).setLoadErrorHandlingPolicy(policy),
                ).build()
                player = active
                active.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        errors += error.errorCode
                        if (hasStaleLinkCause(error) && resolver.lxRecovery.fail(uri) == LxStreamRecovery.Decision.Retry) {
                            val pos = active.currentPosition
                            Handler(Looper.getMainLooper()).post { reopenPlaybackStream(active, 0, pos) }
                        }
                    }
                })
                active.setMediaItems(listOf(first, second), 0, 2_000L)
                active.prepare()
                active.play()
            }
            val active = checkNotNull(player)
            await(device, active, failOnPlayerError = false) { isPlaying && currentMediaItem?.mediaId == "111" }
            onMain(device) {
                assertEquals(2, active.mediaItemCount)
                assertTrue("Recovery must retain the initial seek position", active.currentPosition >= 2_000L)
                active.seekToNextMediaItem()
            }
            await(device, active) { isPlaying && currentMediaItem?.mediaId == "222" }
            assertEquals(2, errors.size)
            assertEquals(listOf("/expired-1.wav", "/expired-2.wav"), requests.filter { it.startsWith("/expired") })
            assertTrue("/backup.wav" in requests)
            assertTrue("/good.wav" in requests)
        } finally {
            onMain(device) { player?.release() }
            installed.forEach { LxUserSourceStore.remove(context, it) }
            wav.delete()
        }
    }

    private fun fixturePlayback(name: String, quality: MusicQuality): NeteasePlaybackSource =
        NeteasePlaybackSource("https://example.invalid/$name.wav", null, "wav", quality)

    private fun item(id: Long): MediaItem = MediaItem.Builder().setMediaId(id.toString())
        .setUri(NeteasePlaybackResolver.uriForSong(id, MusicQuality.Standard)).build()

    private fun onMain(instrumentation: Instrumentation, action: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { failure = runCatching(action).exceptionOrNull() }
        failure?.let { throw it }
    }

    private fun await(
        instrumentation: Instrumentation,
        player: ExoPlayer,
        failOnPlayerError: Boolean = true,
        ready: ExoPlayer.() -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var reached = false
            onMain(instrumentation) {
                if (failOnPlayerError) player.playerError?.let { throw it }
                reached = player.ready()
            }
            if (reached) return
            Thread.sleep(50)
        }
        error("Timed out waiting for Media3 playback state")
    }

    /** Eight seconds of silence, generated for the test and requiring no external media. */
    private fun writeSilentPcm(file: File) {
        val rate = 16_000
        val bytes = 8 * rate * 2
        val sample = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
        sample.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray()).putInt(16)
        sample.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        sample.put("data".toByteArray()).putInt(bytes)
        file.writeBytes(sample.array())
    }
}
