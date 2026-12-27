package com.lladlam.melox.core.network

import com.lladlam.melox.core.music.model.MusicSource
import org.junit.Assert.*
import org.junit.Test

class LxSearchQueryTest {
    @Test fun miguPrefixOnlyRoutesSongSearch() {
        val query = " 咪咕： demo "
        assertEquals("咪咕： demo", lxSearchQuery(query, MeloXSearchKind.Songs, customPlugin = false))
        assertEquals("demo", lxSearchQuery(query, MeloXSearchKind.Playlists, customPlugin = false))
        assertEquals("demo", lxSearchQuery("MG: demo", MeloXSearchKind.Albums, customPlugin = false))
        assertEquals("", lxSearchQuery("咪咕： ", MeloXSearchKind.Artists, customPlugin = false))
        assertEquals("咪咕： demo", lxSearchQuery(query, MeloXSearchKind.Playlists, customPlugin = true))

        val target = lxTipSearchTarget(MusicSource.Kuwo, null, MeloXSearchKind.Albums, query, false, emptySet())
        assertEquals("kw", target?.platform)
        assertEquals("demo", target?.query)
        assertNull(lxTipSearchTarget(MusicSource.Kuwo, null, MeloXSearchKind.Albums, "mg:", false, emptySet()))
    }
}
