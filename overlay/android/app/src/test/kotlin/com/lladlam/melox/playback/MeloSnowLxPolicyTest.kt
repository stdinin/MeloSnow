package com.lladlam.melox.playback

import com.lladlam.melox.core.audio.MeloXPlaybackUnavailableException
import com.lladlam.melox.core.music.model.MusicSource
import org.junit.Assert.*
import org.junit.Test

class MeloSnowLxPolicyTest {
    private val policy = MeloSnowLxPolicy

    @Test fun protectsLocalAndUnsupportedSources() {
        assertFalse(policy.handles(MusicSource.Local))
        assertFalse(policy.handles(MusicSource.Jellyfin))
        assertFalse(policy.handles(null))
        listOf(MusicSource.Netease, MusicSource.Kuwo, MusicSource.Kugou, MusicSource.KugouLite, MusicSource.QQMusic)
            .forEach { assertTrue(policy.handles(it)) }
    }

    @Test fun neverOverridesAuthorization() {
        assertThrows(MeloXPlaybackUnavailableException::class.java) { policy.requireConsent(false, false) }
        assertThrows(MeloXPlaybackUnavailableException::class.java) { policy.requireConsent(true, true) }
        policy.requireConsent(true, false)
    }

    @Test fun onlyAcceptsWebMediaAndSafeHeaders() {
        assertNull(policy.url("file:///sdcard/example"))
        assertNull(policy.url("https://"))
        assertNull(policy.url("https://user@example.org/path"))
        assertEquals("https://example.org/a", policy.url(" https://example.org/a "))
        val result = policy.headers(mapOf("Referer" to "https://example.org/",
            "Host" to "example.com", "Cookie" to "private", "Range" to "bytes=1-",
            "User-Agent" to "bad\r\nInjected: 1", "Authorization" to "private"))
        assertEquals(mapOf("referer" to "https://example.org/"), result)
    }

    @Test fun lxReopenDoesNotCarryOriginalAccountOrOriginHeaders() {
        val inherited = mapOf("Cookie" to "account", "authorization" to "token", "Origin" to "https://old.example")
        val script = mapOf("User-Agent" to "player", "Cookie" to "bad", "Range" to "bytes=0-")
        assertEquals(mapOf("user-agent" to "player"), policy.mediaHeaders(true, inherited, script))
        assertTrue(policy.mediaHeaders(true, inherited, emptyMap()).isEmpty())
        assertEquals(inherited + script, policy.mediaHeaders(false, inherited, script))
    }

    @Test fun mediaKeySeparatesScriptsQualityHeadersAndPolicy() {
        val row = LxUserPlaybackResult("one", "https://example.org/media", sourceQuality = "128k")
        val scope = policy.cacheScope(true, false, "one|two")
        val key = policy.mediaKey(scope, row)
        assertFalse(key.contains("example"))
        assertNotEquals(key, policy.mediaKey(scope, row.copy(sourceId = "two")))
        assertNotEquals(key, policy.mediaKey(scope, row.copy(sourceQuality = "320k")))
        assertNotEquals(key, policy.mediaKey(scope, row.copy(requestHeaders = mapOf("accept" to "audio/*"))))
        assertNotEquals(key, policy.mediaKey(policy.cacheScope(true, false, "two|one"), row))
        assertNotEquals(key, policy.mediaKey(policy.cacheScope(false, false, "one|two"), row))
    }

    @Test fun cancellationCannotStartAnotherScript() {
        var tried = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            for (index in 1..3) {
                lxAttempt {
                    tried++
                    if (index == 1) throw java.io.IOException("unavailable")
                    throw java.util.concurrent.CancellationException("next song")
                }.getOrNull()
            }
        }
        assertEquals(2, tried)
    }

    @Test fun interruptedWaitPreservesInterruptFlag() {
        try {
            assertThrows(InterruptedException::class.java) {
                lxAttempt { throw java.util.concurrent.ExecutionException(InterruptedException()) }
            }
            assertTrue(Thread.currentThread().isInterrupted)
            assertThrows(InterruptedException::class.java) { lxAttempt { fail("must stop") } }
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun onlyNegotiateUntilSuccessAndNeverUpgrade() {
        val visited = mutableListOf<String>()
        val qualities = lxNegotiatedQualities("flac") {
            visited += it
            if (it == "flac") "hires" else it
        }
        assertTrue(visited.isEmpty())
        assertEquals("320k", qualities.first())
        assertEquals(listOf("flac", "320k"), visited)
        assertEquals(listOf("128k"), lxNegotiatedQualities("master") { "128k" }.toList())
        assertTrue(lxNegotiatedQualities("128k") { "flac" }.none())
    }

    @Test fun failedUrlDoesNotBlockARefreshedLinkAndExpires() {
        var clock = 1L
        val failures = LxFailedLinks { clock }
        failures.reject("stale")
        assertFalse(failures.accepts("stale"))
        assertTrue(failures.accepts("fresh"))
        clock += 15000
        assertTrue(failures.accepts("stale"))
        repeat(65) { failures.reject(it.toString()) }
        assertTrue(failures.accepts("0"))
        assertFalse(failures.accepts("64"))
    }
}
