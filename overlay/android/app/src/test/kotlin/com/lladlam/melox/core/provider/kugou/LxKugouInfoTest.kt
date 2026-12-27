package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.*
import com.lladlam.melox.core.provider.lxuser.buildLxMusicInfo
import org.junit.Assert.*
import org.junit.Test

class LxKugouInfoTest {
    @Test fun separateAudioIdFromAlbumAudioIdAndHash() {
        val hash = "ABCDEF"
        val metadata = ProviderTrackMetadata.Kugou(hash, 999L, "88", audioId = 12345678901L)
        val song = MusicTrack(MusicResourceId(MusicSource.Kugou, hash), "Demo", emptyList(), providerMetadata = metadata)
        val restored = requireNotNull(MeloXTrackJson.decode(MeloXTrackJson.encode(song)))
        assertEquals(metadata, restored.providerMetadata)
        val info = buildLxMusicInfo(restored, "kg", "128k")
        assertEquals("12345678901", info["songmid"])
        assertEquals(hash, info["hash"])
        assertEquals(hash, buildLxMusicInfo(song.copy(providerMetadata = metadata.copy(audioId = null)), "kg", "128k")["songmid"])
    }
}
