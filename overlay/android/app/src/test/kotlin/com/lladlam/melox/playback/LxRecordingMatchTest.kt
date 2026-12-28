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

    @Test fun sharedRequestsRespectRecordingMetadataAndScriptOrder() {
        val request = LxRequestKey(target, AudioQualityTier.Standard, "one|two")
        assertEquals(request, request.copy(track = target.copy()))
        assertNotEquals(request, request.copy(track = target.copy(isrc = null)))
        assertNotEquals(request, request.copy(track = target.copy(album = null)))
        assertNotEquals(request, request.copy(scripts = "two|one"))
    }

    @Test fun locatorRoundTripKeepsRecordingAndOnlySameSourceAlbumIds() {
        val fields = lxLocatorMetadata(target.copy(album = MusicAlbumRef(candidate.id, "A")))
        assertEquals("USABC2212345", fields["lxIsrc"])
        assertNull(fields["lxAlbumId"])
        assertEquals(target.album, lxLocatorAlbum(target.id.sourceId, fields::get))
        val album = MusicAlbumRef(target.id, "A")
        val valid = lxLocatorMetadata(target.copy(album = album))
        assertEquals(album, lxLocatorAlbum(target.id.sourceId, valid::get))
        assertNull(lxLocatorAlbum(target.id.sourceId) { null })
    }
    @Test fun sameLeadDoesNotConfuseSoloDuetOrDifferentFeaturedArtist() {
        val duet = target.copy(artists = listOf(MusicArtistRef(name = "Artist"), MusicArtistRef(name = "Guest")),
            isrc = null)
        val solo = candidate
        val differentGuest = candidate.copy(artists = listOf(MusicArtistRef(name = "Artist"), MusicArtistRef(name = "Other")))
        val reversed = candidate.copy(artists = duet.artists.reversed())
        assertNull(lxRecordingMatch(source, duet, listOf(solo, differentGuest)))
        assertEquals(reversed, lxRecordingMatch(source, duet, listOf(solo, differentGuest, reversed)))
        // Exact standard recording identity may reconcile a provider's incomplete artist credits.
        val exact = solo.copy(isrc = "USABC2212345")
        assertEquals(exact, lxRecordingMatch(source, duet.copy(isrc = target.isrc), listOf(exact)))
    }
}
