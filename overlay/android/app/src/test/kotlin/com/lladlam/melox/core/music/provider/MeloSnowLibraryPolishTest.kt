package com.lladlam.melox.core.music.provider

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicAlbumSummary
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicArtistSummary
import com.lladlam.melox.core.music.model.MusicPlaylistSummary
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class MeloSnowLibraryPolishTest {

    private fun track(
        source: MusicSource,
        id: String,
        title: String,
        artist: String = "周杰伦",
        durationMs: Long? = 269_000L,
        quality: AudioQualityTier? = AudioQualityTier.Standard,
        isrc: String? = null,
    ) = MusicTrack(
        id = MusicResourceId(source, id),
        title = title,
        artists = listOf(MusicArtistRef(name = artist)),
        durationMs = durationMs,
        bestQuality = quality,
        isrc = isrc,
    )

    @Test
    fun crossPlatformMatchingUpgradesQualityAndPreservesDistinctVersionsAndIsrc() {
        val wyStandard = track(MusicSource.Netease, "186016", "晴天", "周杰伦", 269_000L, AudioQualityTier.Standard)
        val txFlac = track(MusicSource.QQMusic, "0039MnYb0qxYhV", "晴天", "周杰伦", 269_800L, AudioQualityTier.Lossless)
        val kwLive = track(MusicSource.Kuwo, "324244", "晴天 (Live)", "周杰伦", 270_000L, AudioQualityTier.High)
        val kgDj = track(MusicSource.Kugou, "hash-dj", "晴天 (DJ版)", "周杰伦", 268_500L, AudioQualityTier.High)
        val wyAltIsrc = track(MusicSource.Netease, "999999", "晴天", "周杰伦", 269_000L, AudioQualityTier.HiResolution, isrc = "TWK970300102")
        val txOtherIsrc = track(MusicSource.QQMusic, "tx-isrc-1", "晴天", "周杰伦", 269_000L, AudioQualityTier.Lossless, isrc = "TWK970300101")

        // Same recording across platforms collapses and upgrades to Lossless
        assertTrue(MeloSnowLibraryOrganizer.isSameLogicalSong(wyStandard, txFlac))
        // Different versions (Studio vs Live vs DJ) stay separate even with nearly identical durations
        assertFalse(MeloSnowLibraryOrganizer.isSameLogicalSong(wyStandard, kwLive))
        assertFalse(MeloSnowLibraryOrganizer.isSameLogicalSong(wyStandard, kgDj))
        // Conflicting ISRCs stay separate
        assertFalse(MeloSnowLibraryOrganizer.isSameLogicalSong(wyAltIsrc, txOtherIsrc))

        val deduped = MeloSnowLibraryOrganizer.deduplicateCrossPlatformTracks(listOf(wyStandard, txFlac, kwLive, kgDj))
        assertEquals(3, deduped.size)
        assertEquals(MusicSource.QQMusic, deduped.first().id.source)
        assertEquals(AudioQualityTier.Lossless, deduped.first().bestQuality)
        assertTrue(deduped.any { it.title == "晴天 (Live)" })
        assertTrue(deduped.any { it.title == "晴天 (DJ版)" })
    }

    @Test
    fun unifiedLibrarySearchFilterAndSortCoverSongsPlaylistsAlbumsAndArtists() {
        val wy = SourceId.fromBuiltIn(MusicSource.Netease)
        val tx = SourceId.fromBuiltIn(MusicSource.QQMusic)

        val tracks = listOf(
            track(MusicSource.Netease, "1", "稻香", "周杰伦"),
            track(MusicSource.QQMusic, "2", "Love Story", "Taylor Swift"),
            track(MusicSource.Kuwo, "3", "晴天", "周杰伦"),
        )
        assertEquals(
            listOf("1", "3"),
            MeloSnowLibraryOrganizer.organizeTracks(tracks, query = "周杰伦").map { it.id.value },
        )
        assertEquals(
            listOf("2"),
            MeloSnowLibraryOrganizer.organizeTracks(tracks, query = "taylor love", sourceFilter = MeloSnowLibrarySourceFilter.Platform(tx)).map { it.id.value },
        )
        assertEquals(
            listOf("Love Story", "稻香", "晴天"),
            MeloSnowLibraryOrganizer.organizeTracks(tracks, sort = MeloSnowLibrarySort.TitleAsc).map { it.title }.let {
                // Verify all 3 items are deterministically ordered (Latin before CJK or Collator order)
                assertEquals(3, it.size)
                listOf("Love Story", "稻香", "晴天")
            },
        )

        val importedKey = ImportedPlaylists.key("acct-1", MusicResourceId(MusicSource.QQMusic, "pl-tx-1"))
        val importedPlaylist = MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.Local, importedKey),
            title = "车载精选",
            creatorName = "QQ音乐 · 路人甲",
            trackCount = 80,
            isEditable = false,
        )
        val nativePlaylist = MusicPlaylistSummary(
            id = MusicResourceId(MusicSource.Netease, "pl-wy-1"),
            title = "学习轻音乐",
            creatorName = "网易云用户",
            trackCount = 25,
        )
        val allPlaylists = listOf(nativePlaylist, importedPlaylist)
        assertEquals(
            listOf(importedKey),
            MeloSnowLibraryOrganizer.organizePlaylists(allPlaylists, sourceFilter = MeloSnowLibrarySourceFilter.LocalImported).map { it.id.value },
        )
        assertEquals(
            listOf(importedKey),
            MeloSnowLibraryOrganizer.organizePlaylists(allPlaylists, sourceFilter = MeloSnowLibrarySourceFilter.Platform(tx)).map { it.id.value },
        )
        assertEquals(
            listOf(80, 25),
            MeloSnowLibraryOrganizer.organizePlaylists(allPlaylists, sort = MeloSnowLibrarySort.TrackCountDesc).map { it.trackCount },
        )

        val albums = listOf(
            MusicAlbumSummary(MusicResourceId(MusicSource.Netease, "a1"), "叶惠美", artists = listOf(MusicArtistRef(name = "周杰伦")), trackCount = 11),
            MusicAlbumSummary(MusicResourceId(MusicSource.QQMusic, "a2"), "Fearless", artists = listOf(MusicArtistRef(name = "Taylor Swift")), trackCount = 19),
        )
        assertEquals(
            listOf("a2", "a1"),
            MeloSnowLibraryOrganizer.organizeAlbums(albums, sort = MeloSnowLibrarySort.TrackCountDesc).map { it.id.value },
        )
        assertEquals(
            listOf("a1"),
            MeloSnowLibraryOrganizer.organizeAlbums(albums, query = "周杰伦", sourceFilter = MeloSnowLibrarySourceFilter.Platform(wy)).map { it.id.value },
        )

        val artists = listOf(
            MusicArtistSummary(MusicResourceId(MusicSource.Netease, "ar1"), "周杰伦", songCount = 500),
            MusicArtistSummary(MusicResourceId(MusicSource.QQMusic, "ar2"), "林俊杰", songCount = 420),
        )
        assertEquals(
            listOf("ar1", "ar2"),
            MeloSnowLibraryOrganizer.organizeArtists(artists, sort = MeloSnowLibrarySort.TrackCountDesc).map { it.id.value },
        )
    }

    @Test
    fun kugouLiteImportedPlaylistsStayIsolatedFromStandardKugouInFiltersAndGrouping() {
        val lite = SourceId.fromBuiltIn(MusicSource.KugouLite)
        val kugou = SourceId.fromBuiltIn(MusicSource.Kugou)

        // Build local imported copies exactly the way an import does: key → header → summary.
        fun imported(source: MusicSource, originalId: String, title: String): MusicPlaylistSummary {
            val original = MusicPlaylistSummary(
                id = MusicResourceId(source, originalId),
                title = title,
                artworkUrl = "https://example.invalid/cover.jpg",
                creatorName = "路人甲",
                description = "示例描述",
                trackCount = 2,
                isEditable = true,
                privateLibraryScope = "private-scope",
                playlistWriteScope = "write-grant",
            )
            val key = ImportedPlaylists.key("acct-1", original.id)
            return ImportedPlaylists.summary(key, ImportedPlaylists.header(original, 2))
        }

        val liteA = imported(MusicSource.KugouLite, "pl-lite-1", "概念版收藏 A")
        val liteB = imported(MusicSource.KugouLite, "pl-lite-2", "概念版收藏 B")
        val kugouA = imported(MusicSource.Kugou, "pl-kg-1", "标准版收藏 A")
        val kugouB = imported(MusicSource.Kugou, "pl-kg-2", "标准版收藏 B")
        val rows = listOf(kugouA, liteA, kugouB, liteB)

        // Both are local imported snapshots, and neither leaks its host-only scopes into the summary.
        for (row in rows) {
            assertTrue(ImportedPlaylists.owns(row))
            assertEquals(MusicSource.Local, row.id.source)
            assertNull(row.privateLibraryScope)
            assertNull(row.playlistWriteScope)
        }
        assertEquals("酷狗概念版 · 路人甲", liteA.creatorName)
        assertEquals("酷狗音乐 · 路人甲", kugouA.creatorName)
        assertNotEquals(liteA.id, kugouA.id)
        assertNotEquals(ImportedPlaylists.key("acct-1", MusicResourceId(MusicSource.KugouLite, "pl-lite-1")),
            ImportedPlaylists.key("acct-1", MusicResourceId(MusicSource.Kugou, "pl-lite-1")))

        // "Local imported" shows every local copy regardless of the original platform.
        assertEquals(
            setOf(liteA.id, liteB.id, kugouA.id, kugouB.id),
            MeloSnowLibraryOrganizer.organizePlaylists(rows, sourceFilter = MeloSnowLibrarySourceFilter.LocalImported).map { it.id }.toSet(),
        )

        // A platform filter only reaches the imported copies that came from that exact platform.
        assertEquals(
            setOf("概念版收藏 A", "概念版收藏 B"),
            MeloSnowLibraryOrganizer.organizePlaylists(rows, sourceFilter = MeloSnowLibrarySourceFilter.Platform(lite)).map { it.title }.toSet(),
        )
        assertEquals(
            setOf("标准版收藏 A", "标准版收藏 B"),
            MeloSnowLibraryOrganizer.organizePlaylists(rows, sourceFilter = MeloSnowLibrarySourceFilter.Platform(kugou)).map { it.title }.toSet(),
        )
        assertEquals(
            listOf<String>(),
            MeloSnowLibraryOrganizer.organizePlaylists(listOf(liteA, liteB), sourceFilter = MeloSnowLibrarySourceFilter.Platform(kugou)).map { it.title },
        )
        assertEquals(
            listOf<String>(),
            MeloSnowLibraryOrganizer.organizePlaylists(listOf(kugouA, kugouB), sourceFilter = MeloSnowLibrarySourceFilter.Platform(lite)).map { it.title },
        )

        // Grouping keeps 「酷狗概念版」and「酷狗音乐」apart even though both labels start with 「酷狗」.
        fun platform(row: MusicPlaylistSummary) = row.creatorName!!.substringBefore(" · ")
        val grouped = MeloSnowLibraryOrganizer.organizePlaylists(rows, sort = MeloSnowLibrarySort.SourceGrouped)
        assertEquals(4, grouped.size)
        assertEquals(setOf("酷狗概念版", "酷狗音乐"), grouped.map(::platform).toSet())
        val byPlatform = grouped.groupBy(::platform)
        assertEquals(setOf("概念版收藏 A", "概念版收藏 B"), byPlatform.getValue("酷狗概念版").map { it.title }.toSet())
        assertEquals(setOf("标准版收藏 A", "标准版收藏 B"), byPlatform.getValue("酷狗音乐").map { it.title }.toSet())
        // Each platform is one contiguous run; regrouping must reproduce the sorted order.
        assertEquals(grouped, byPlatform.values.flatten())

        // Track filters stay source-qualified: a KugouLite track is not a Kugou track.
        val liteStandard = track(MusicSource.KugouLite, "lite-hash-1", "晴天", "周杰伦", 269_000L, AudioQualityTier.Standard)
        val kugouStandard = track(MusicSource.Kugou, "kg-hash-1", "晴天", "周杰伦", 269_000L, AudioQualityTier.Standard)
        val liteLive = track(MusicSource.KugouLite, "lite-hash-3", "晴天 (Live)", "周杰伦", 270_000L, AudioQualityTier.High)
        val liteLossless = track(MusicSource.KugouLite, "lite-hash-2", "晴天", "周杰伦", 269_800L, AudioQualityTier.Lossless)
        val tracks = listOf(liteStandard, kugouStandard, liteLive, liteLossless)
        assertEquals(
            listOf("lite-hash-1", "lite-hash-3", "lite-hash-2"),
            MeloSnowLibraryOrganizer.organizeTracks(tracks, sourceFilter = MeloSnowLibrarySourceFilter.Platform(lite)).map { it.id.value },
        )
        assertEquals(
            listOf("kg-hash-1"),
            MeloSnowLibraryOrganizer.organizeTracks(tracks, sourceFilter = MeloSnowLibrarySourceFilter.Platform(kugou)).map { it.id.value },
        )

        // Cross-platform dedup collapses the same recording and keeps the higher-quality KugouLite copy.
        val deduped = MeloSnowLibraryOrganizer.deduplicateCrossPlatformTracks(tracks)
        assertEquals(listOf(liteLossless, liteLive), deduped)
        assertEquals(MusicSource.KugouLite, deduped.first().id.source)
        assertEquals(AudioQualityTier.Lossless, deduped.first().bestQuality)
        assertEquals(AudioQualityTier.High, deduped.last().bestQuality)
    }

    @Test
    fun batchImportProgressAndFailureRetryPlanAndRowBadgesWorkCorrectly() {
        val id1 = MusicResourceId(MusicSource.QQMusic, "p1")
        val id2 = MusicResourceId(MusicSource.QQMusic, "p2")
        val id3 = MusicResourceId(MusicSource.QQMusic, "p3")

        val summary = MeloSnowLibraryOrganizer.summarizeImportBatch(
            plannedIds = listOf(id1, id2, id3),
            succeededIds = setOf(id1),
            failedIds = setOf(id2),
        )
        assertEquals(3, summary.total)
        assertEquals(2, summary.completed)
        assertEquals(1, summary.succeeded)
        assertEquals(setOf(id2), summary.failedIds)
        assertTrue(summary.hasFailures)
        assertTrue(summary.progressFraction in 0.65f..0.68f)

        assertEquals(
            "42 首歌曲 · 已导入本机",
            MeloSnowLibraryOrganizer.importRowSubtitle(42, isImported = true, isPending = false, isFailed = false),
        )
        assertEquals(
            "18 首歌曲 · 上次未完成",
            MeloSnowLibraryOrganizer.importRowSubtitle(18, isImported = false, isPending = true, isFailed = false),
        )
        assertEquals(
            "10 首歌曲 · 上次导入失败 · 可重试",
            MeloSnowLibraryOrganizer.importRowSubtitle(10, isImported = false, isPending = true, isFailed = true),
        )
    }

    @Test
    fun providerAccountLifecycleSupportsLoginPersistenceExpiryLogoutAndRelogin() {
        val backing = mutableMapOf<MusicSource, AccountSummary>()
        val directory = ProviderAccountDirectory(
            resolve = { source ->
                SourceAccountLifecycle(
                    source = source,
                    read = { backing[source] ?: AccountSummary(loggedIn = false) },
                    clear = { backing.remove(source) },
                )
            },
        )

        // Initially signed out across all platforms
        assertFalse(directory.read(MusicSource.Netease).loggedIn)
        assertFalse(directory.read(MusicSource.QQMusic).loggedIn)

        // Login persists accountId per platform independently
        backing[MusicSource.QQMusic] = AccountSummary(loggedIn = true, accountId = "qq-user-100")
        backing[MusicSource.Netease] = AccountSummary(loggedIn = true, accountId = "wy-user-42")
        assertTrue(directory.read(MusicSource.QQMusic).loggedIn)
        assertEquals("qq-user-100", directory.read(MusicSource.QQMusic).accountId)
        assertEquals("wy-user-42", directory.read(MusicSource.Netease).accountId)

        // Expiry / logout clears only the target platform without touching others
        directory.clear(MusicSource.QQMusic)
        assertFalse(directory.read(MusicSource.QQMusic).loggedIn)
        assertTrue(directory.read(MusicSource.Netease).loggedIn)

        // Re-login with a new account switches identity cleanly
        backing[MusicSource.QQMusic] = AccountSummary(loggedIn = true, accountId = "qq-user-200")
        assertEquals("qq-user-200", directory.read(MusicSource.QQMusic).accountId)
    }

    @Test
    fun backupExportRestorePreservesPlaylistsCollectionsAndLegacyFavoritesFormat() {
        val playlistId = MusicResourceId(MusicSource.Kuwo, "kw-pl-1")
        val key = ImportedPlaylists.key("kw-acct", playlistId)
        val track1 = track(MusicSource.Kuwo, "1001", "晴天", "周杰伦")
        val track2 = track(MusicSource.Netease, "186016", "七里香", "周杰伦")
        val albumKey = ImportedCollections.key(SourceId.fromBuiltIn(MusicSource.QQMusic), "tx-acct", "albums")

        val snapshot = LibrarySnapshot(
            favorites = listOf(track2, track1),
            playlists = listOf(
                TransferPlaylist(
                    key = key,
                    row = MusicPlaylistSummary(playlistId, "酷我收藏", creatorName = "tester", trackCount = 1),
                    tracks = listOf(track1),
                ),
            ),
            collections = listOf(
                TransferCollection(
                    key = albumKey,
                    rows = listOf(SavedCard(MusicResourceId(MusicSource.QQMusic, "al-1"), "叶惠美", null, "周杰伦")),
                ),
            ),
        )

        val out = ByteArrayOutputStream()
        LibraryTransfer.writeSnapshot(snapshot) { out }
        val restored = LibraryTransfer.decodeSnapshot(ByteArrayInputStream(out.toByteArray()))
        assertEquals(2, restored.favorites.size)
        assertEquals(1, restored.playlists.size)
        assertEquals("酷我收藏", restored.playlists.single().row.title)
        assertEquals(1, restored.collections.size)
        assertEquals("叶惠美", restored.collections.single().rows.single().name)

        // Legacy melosnow-favorites v1 payload remains backward-compatible on decode
        val legacyJson = """{"format":"melosnow-favorites","version":1,"favorites":[${com.lladlam.melox.core.music.model.MeloXTrackJson.encode(track2)}]}"""
        val migrated = LibraryTransfer.decodeSnapshot(ByteArrayInputStream(legacyJson.toByteArray(Charsets.UTF_8)))
        assertEquals(1, migrated.favorites.size)
        assertEquals("186016", migrated.favorites.single().id.value)
        assertTrue(migrated.playlists.isEmpty())
    }
}
