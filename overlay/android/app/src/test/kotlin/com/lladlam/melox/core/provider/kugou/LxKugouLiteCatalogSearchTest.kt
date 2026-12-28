package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LxKugouLiteCatalogSearchTest {
    private fun nativeTrack(source: MusicSource = MusicSource.KugouLite) =
        MusicTrack(MusicResourceId(source, "ABCD"), "Sample", listOf(MusicArtistRef(name = "Artist")),
            album = MusicAlbumRef(MusicResourceId(source, "0"), "A &amp; B <em>Release</em>"),
            availability = TrackAvailability.Playable,
            providerMetadata = ProviderTrackMetadata.Kugou("ABCD", albumAudioId = 55, albumId = "0"))

    @Test fun publicMetadataKeepsConceptIdentityAndDistinctAudioIdsWithoutGrantingPlayback() {
        val row = JSONObject("""{"Audioid":55,"FileHash":"ABCD","FileSize":1234,"HQFileHash":"EFGH","HQFileSize":2345}""")
        val track = requireNotNull(lxKugouLiteCatalogTrack(row) { nativeTrack() })
        assertEquals(MusicSource.KugouLite, track.id.source)
        assertEquals(TrackAvailability.Unknown, track.availability)
        assertEquals("A & B Release", track.album?.name)
        assertNull(track.album?.id)
        val metadata = track.providerMetadata as ProviderTrackMetadata.Kugou
        assertNull(metadata.albumAudioId)
        assertEquals(55L, metadata.audioId)
        assertEquals("EFGH", metadata.qualityVariants["320k"]?.hash)
        assertNull(metadata.albumId)
        assertNull(lxKugouLiteCatalogTrack(row) { nativeTrack(MusicSource.Kugou) })
    }

    @Test fun publicSingerIdsRemainConceptEditionIds() {
        val row = JSONObject("""{"Singers":[{"name":"<em>First</em>","id":71},{"name":"Second","id":0}]}""")
        val singers = requireNotNull(lxKugouLiteCatalogTrack(row) { nativeTrack() }).artists
        assertEquals(listOf("First", "Second"), singers.map { it.name })
        assertEquals(MusicResourceId(MusicSource.KugouLite, "71"), singers.first().id)
        assertNull(singers.last().id)
        assertEquals(MusicResourceId(MusicSource.Kugou, "71"),
            lxKugouSearchArtists(row, MusicSource.Kugou, emptyList()).first().id)
    }

    @Test fun albumAudioIdIsOnlyTakenFromItsOwnField() {
        val row = JSONObject("""{"MixSongID":22,"Audioid":55}""")
        val metadata = requireNotNull(lxKugouLiteCatalogTrack(row) { nativeTrack() }).providerMetadata as ProviderTrackMetadata.Kugou
        assertEquals(22L, metadata.albumAudioId)
        assertEquals(55L, metadata.audioId)
    }
}
