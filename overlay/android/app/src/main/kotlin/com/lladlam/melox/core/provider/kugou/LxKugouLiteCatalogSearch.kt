package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import org.json.JSONObject

/**
 * The ordinary KG public catalog is also suitable for concept-edition metadata.
 * Do not use its account, playback, or entitlement identity for the concept app.
 */
internal fun lxKugouLiteCatalogTrack(
    row: JSONObject,
    parse: (JSONObject) -> MusicTrack?,
): MusicTrack? {
    val track = parse(row) ?: return null
    if (track.id.sourceId != SourceId.fromBuiltIn(MusicSource.KugouLite)) return null
    val metadata = track.providerMetadata as? ProviderTrackMetadata.Kugou ?: return null
    val albumAudioId = kugouFirstLong(row, "album_audio_id", "MixSongID", "mixsongid", "AlbumAudioID")
        .takeIf { it > 0L }
    val audioId = kugouFirstLong(row, "Audioid", "AudioID", "audio_id").takeIf { it > 0L }
    return track.copy(
        // Search advertisements do not prove that a specific account can play a track.
        availability = TrackAvailability.Unknown,
        artists = lxKugouSearchArtists(row, MusicSource.KugouLite, track.artists),
        album = track.album?.let { album ->
            val name = cleanLxKugouAlbumName(album.name)
            album.copy(name = name, id = album.id?.takeUnless { it.value == "0" })
                .takeIf { name.isNotBlank() }
        },
        providerMetadata = metadata.copy(
            albumAudioId = albumAudioId,
            audioId = audioId,
            albumId = metadata.albumId?.takeUnless { it == "0" },
            qualityVariants = lxKugouQualityVariants(row),
        ),
        isrc = lxRecordingCode(row),
    )
}
