package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import org.junit.Assert.assertEquals
import org.junit.Test

class LxSearchRecordingIdentityTest {
    private fun track(id: String, album: String? = "Sample release", albumId: String? = null,
                      duration: Long? = 180_000, isrc: String? = null, source: MusicSource = MusicSource.Netease) =
        MusicTrack(MusicResourceId(source, id), "Sample song", listOf(MusicArtistRef(name = "Sample artist")),
            album = album?.let { MusicAlbumRef(albumId?.let { v -> MusicResourceId(source, v) }, it) },
            durationMs = duration, isrc = isrc)

    private fun result(vararg tracks: MusicTrack) =
        lxDeduplicateAndRankSongs("Sample song", tracks.toList(), LxUnifiedDeduplicationMode.CollapseIdenticalRecording)

    @Test fun unknownTimingDoesNotProveDuplicates() {
        assertEquals(2, result(track("1", duration = null), track("2")).size)
    }

    @Test fun distinctReleasesKeepTheirOwnTrackIds() {
        assertEquals(2, result(track("1"), track("2", album = "Alternate release")).size)
        assertEquals(2, result(track("1", albumId = "101"), track("2", albumId = "102")).size)
        assertEquals(2, result(track("1", album = null), track("2", album = null)).size)
    }

    @Test fun matchingReleaseAndDurationRetainsAlternate() {
        val result = result(track("1"), track("2", duration = 180_500, source = MusicSource.QQMusic))
        assertEquals(1, result.size)
        assertEquals("2", result.single().alternates.single().id.value)
    }

    @Test fun recordingCodeCanIdentifyReissueWithoutTiming() {
        val result = result(track("1", isrc = "USAAA2600001", duration = null),
            track("2", album = "Reissue", isrc = "USAAA2600001", duration = null))
        assertEquals(1, result.size)
    }

    @Test fun missingPrimaryCodeCannotHideConflictingAlternateCodes() {
        assertEquals(2, result(track("1"), track("2", isrc = "USAAA2600001"), track("3", isrc = "USAAA2600002")).size)
    }

    @Test fun conflictingRecordingCodesStaySeparate() {
        assertEquals(2, result(track("1", isrc = "USAAA2600001"), track("2", isrc = "USAAA2600002")).size)
    }
}
