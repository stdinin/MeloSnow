package com.lladlam.melox.core.provider.kuwo

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxKuwoCatalogTest {
    @Test fun albumPageUsesZeroBasedOffsetAndKeepsSource() {
        val url = kwWindow("https://search.kuwo.cn/r.s", 3, 25).build()
        assertEquals("2", url.queryParameter("pn"))
        assertEquals("25", url.queryParameter("rn"))
        val album = MusicAlbumSummary(MusicResourceId(MusicSource.Kuwo, "9"), "demo")
        val tracks = kwTracks(JSONObject("""{"musiclist":[{},{"id":"MUSIC_42","name":"A"}]}"""), album)
        assertEquals("MUSIC_42", tracks.single().getString("MUSICRID"))
        assertEquals("9", tracks.single().getString("ALBUMID"))
        assertThrows(IllegalArgumentException::class.java) { kwId("-1") }
    }
}
