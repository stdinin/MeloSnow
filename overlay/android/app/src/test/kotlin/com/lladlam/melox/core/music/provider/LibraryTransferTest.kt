package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.*
import org.junit.Assert.*
import org.junit.Test

class LibraryTransferTest {
    private val id = MusicResourceId(MusicSource.QQMusic, "synthetic-track")
    private val track = MusicTrack(id, "测试曲目", listOf(MusicArtistRef(name = "示例作者")),
        providerMetadata = ProviderTrackMetadata.QQMusic("mid", "media", 42))

    @Test fun exportsIdentityButNotCredentialsOrDeviceSpecificData() {
        val extra = track.copy(
            artworkUrl = "https://example.invalid/?token=secret",
            persistenceExtras = """{"source":"qq_music","id":"synthetic-track","credential":"secret"}""",
            availability = TrackAvailability.Playable,
        )
        val deviceOnly = MusicTrack(MusicResourceId(MusicSource.Local, "content://device/file"), "本地", emptyList(),
            providerMetadata = ProviderTrackMetadata.Local("content://device/file", "private-file"))
        val pluginOnly = track.copy(id = MusicResourceId(requireNotNull(SourceId.parse("plugin:example.test")), "private"))
        val raw = LibraryTransfer.encode(listOf(extra, deviceOnly, pluginOnly))
        assertFalse(raw.decodeToString().contains("secret"))
        assertFalse(raw.decodeToString().contains("content://"))
        assertFalse(raw.decodeToString().contains("plugin:"))
        assertEquals(listOf(track), LibraryTransfer.decode(raw.inputStream()))
    }

    @Test fun stripsPlaylistMembershipAndPlaybackUrls() {
        val membership = track.copy(id = MusicResourceId(MusicSource.YouTubeMusic, "video"),
            providerMetadata = ProviderTrackMetadata.YouTube("video", "private-membership"))
        val apple = track.copy(id = MusicResourceId(MusicSource.AppleMusic, "apple"),
            providerMetadata = ProviderTrackMetadata.AppleMusic("apple", "cn", "https://example.invalid/preview?secret"))
        val raw = LibraryTransfer.encode(listOf(membership, apple))
        assertFalse(raw.decodeToString().contains("private-membership"))
        assertFalse(raw.decodeToString().contains("secret"))
    }

    @Test fun retainsMiguIdentityAndFormatsWithoutLyricLinks() {
        val migu = track.copy(
            id = MusicResourceId(requireNotNull(SourceId.parse("migu")), "song.copyright"),
            providerMetadata = ProviderTrackMetadata.Migu(mapOf(AudioQualityTier.Lossless to 4096L),
                lrcUrl = "https://example.invalid/lyrics?secret"),
            bestQuality = AudioQualityTier.Lossless,
        )
        val raw = LibraryTransfer.encode(listOf(migu))
        assertFalse(raw.decodeToString().contains("secret"))
        assertEquals(migu.copy(providerMetadata = ProviderTrackMetadata.Migu(mapOf(AudioQualityTier.Lossless to 4096L))),
            LibraryTransfer.decode(raw.inputStream()).single())
    }

    @Test fun rejectsBadVersionTruncationTrailingDataAndForeignTrack() {
        val valid = LibraryTransfer.encode(listOf(track)).decodeToString()
        for (bad in listOf(valid.replace("\"version\":1", "\"version\":2"), valid.dropLast(1), valid + "{}",
            valid.replace("\"source\":\"qq_music\"", "\"source\":\"local\""),
            valid.replace("\"title\":\"测试曲目\"", "\"title\":\"\""))) {
            assertTrue(runCatching { LibraryTransfer.decode(bad.byteInputStream()) }.isFailure)
        }
        assertTrue(runCatching { LibraryTransfer.decode(("[".repeat(64) + "]".repeat(64)).byteInputStream()) }.isFailure)
    }

    @Test fun repeatedTracksDoNotDuplicateOnMerge() {
        val decoded = LibraryTransfer.decode(LibraryTransfer.encode(listOf(track, track)).inputStream())
        assertEquals(listOf(track), decoded)
        assertEquals(listOf(track), mergeImportedFavorites(listOf(track), listOf(track), decoded))
    }
}
