package com.lladlam.melox.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackHttpHeadersTest {
    @Test fun sourceHeadersHavePrecedenceRegardlessOfCase() {
        val headers = playbackHttpHeaders(linkedMapOf(
            "referer" to "http://127.0.0.1/test-source",
            "User-Agent" to "MeloSnow QA backup",
            "Accept" to "audio/wav",
        ))
        assertEquals(mapOf(
            "referer" to "http://127.0.0.1/test-source",
            "user-agent" to "MeloSnow QA backup",
            "accept" to "audio/wav",
        ), headers)
    }

    @Test fun absentOverridesKeepTheOriginalPlaybackDefaults() {
        val headers = playbackHttpHeaders(mapOf("accept" to "audio/wav"))
        assertEquals("https://music.163.com/", headers["referer"])
        assertEquals(playbackHttpHeaders(emptyMap())["user-agent"], headers["user-agent"])
        assertEquals("audio/wav", headers["accept"])
    }
}
