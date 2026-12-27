package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.*
import org.junit.Assert.*
import org.junit.Test

class LxRecordingMatchTest {
    private val source = MusicSource.Kuwo
    private val target = MusicTrack(MusicResourceId(MusicSource.QQMusic, "mid"), "Demo",
        listOf(MusicArtistRef(name = "Artist")), album = MusicAlbumRef(name = "A"), isrc = "US-ABC-22-12345")
    private val candidate = target.copy(id = MusicResourceId(source, "123"), isrc = null)

    @Test fun exactRecordingBeatsAlbumButNeverChangesVersions() {
        val exact = candidate.copy(isrc = "USABC2212345", album = null)
        val live = exact.copy(title = "Demo (Live)")
        assertEquals(exact, lxRecordingMatch(source, target, listOf(live, candidate, exact)))
        assertNull(lxRecordingMatch(source, target, listOf(live, candidate.copy(isrc = "USABC2212346"))))
    }

    @Test fun albumBreaksTiesAndSubstringsAreNotArtistCredits() {
        val other = candidate.copy(album = null)
        assertEquals(candidate, lxRecordingMatch(source, target, listOf(other, candidate)))
        assertNull(lxRecordingMatch(source, target, listOf(target,
            candidate.copy(artists = listOf(MusicArtistRef(name = "Artist Two"))),
            candidate.copy(availability = TrackAvailability.SubscriptionRequired))))
    }
}
