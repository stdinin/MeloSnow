package com.lladlam.melox.core.music.provider

import android.content.Context
import com.lladlam.melox.core.music.model.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

internal data class TransferPlaylist(val key: String, val row: MusicPlaylistSummary, val tracks: List<MusicTrack>)
internal data class TransferCollection(val key: String, val rows: List<SavedCard>)
internal data class LibrarySnapshot(
    val favorites: List<MusicTrack>,
    val playlists: List<TransferPlaylist> = emptyList(),
    val collections: List<TransferCollection> = emptyList(),
)

/** User-selected, metadata-only document. Never a session backup or a live-sync transport. */
internal object LibraryTransfer {
    private const val format = "melosnow-library"
    private const val favoritesFormat = "melosnow-favorites"
    private const val version = 1
    private const val maxBytes = 16 * 1024 * 1024
    internal const val maxRows = 25_000
    private const val maxFiles = 2_000
    private const val maxDepth = 32
    private val playlistPattern = Regex("melosnow-import-[a-f0-9]{64}")
    private val collectionPattern = Regex("(albums|artists)-melosnow-import-[a-f0-9]{64}")

    data class Report(val tracks: Int, val skipped: Int = 0, val playlists: Int = 0, val cards: Int = 0)

    internal fun playlistKey(key: String) = playlistPattern.matches(key)
    internal fun collectionKey(key: String) = collectionPattern.matches(key)

    // Local handles, private-server IDs and opaque plugin data are not portable.
    private fun portable(id: MusicResourceId): Boolean =
        (id.sourceId.value == "migu" || id.sourceId.builtIn?.let { it != MusicSource.Local && it != MusicSource.Jellyfin } == true) &&
            id.value.length <= 4096 && id.value.none(Char::isISOControl) && !id.value.contains("://")

    internal fun portableTrack(track: MusicTrack): MusicTrack? {
        if (!portable(track.id)) return null
        return track.copy(
            artists = track.artists.map { it.copy(id = it.id?.takeIf(::portable)) },
            album = track.album?.let { it.copy(id = it.id?.takeIf(::portable), artworkUrl = null) },
            artworkUrl = null,
            availability = TrackAvailability.Unknown,
            providerMetadata = when (val meta = track.providerMetadata) {
                is ProviderTrackMetadata.Local -> ProviderTrackMetadata.Empty
                is ProviderTrackMetadata.Migu -> meta.copy(lrcUrl = null, mrcUrl = null, trcUrl = null)
                is ProviderTrackMetadata.AppleMusic -> meta.copy(previewUrl = null)
                is ProviderTrackMetadata.YouTube -> meta.copy(setVideoId = null)
                else -> meta
            },
            persistenceExtras = null,
            albumTrackId = null,
        )
    }

    internal fun playlistRow(meta: JSONObject): MusicPlaylistSummary {
        val source = requireNotNull(SourceId.parse(meta.getString("source")))
        return MusicPlaylistSummary(
            MusicResourceId(source, meta.getString("id")),
            meta.getString("title").also { require(it.isNotBlank()) },
            artworkUrl = meta.opt("cover") as? String,
            creatorName = meta.opt("creator") as? String,
            description = meta.opt("description") as? String,
            isEditable = false,
            trackCount = meta.getInt("count"),
        )
    }

    private fun portablePlaylist(list: TransferPlaylist): TransferPlaylist? {
        require(playlistKey(list.key))
        if (!portable(list.row.id) || list.tracks.any { !portable(it.id) }) return null
        require(list.row.title.isNotBlank() && list.tracks.all { it.id.sourceId == list.row.id.sourceId })
        val row = MusicPlaylistSummary(list.row.id, list.row.title, creatorName = list.row.creatorName,
            description = list.row.description, isEditable = false, trackCount = list.tracks.size)
        return list.copy(row = row, tracks = list.tracks.map { requireNotNull(portableTrack(it)) })
    }

    private fun portableCollection(collection: TransferCollection): TransferCollection? {
        require(collectionKey(collection.key))
        if (collection.rows.any { !portable(it.id) }) return null
        require(collection.rows.all { it.name.isNotBlank() && it.id.sourceId == collection.rows.first().id.sourceId })
        return collection.copy(rows = collection.rows.distinctBy { it.id }.map { it.copy(image = null) })
    }

    private fun portableSnapshot(snapshot: LibrarySnapshot): LibrarySnapshot {
        require(snapshot.playlists.size + snapshot.collections.size <= maxFiles)
        val total = snapshot.favorites.size.toLong() + snapshot.playlists.sumOf { it.tracks.size.toLong() } +
            snapshot.collections.sumOf { it.rows.size.toLong() }
        require(total <= maxRows)
        require(snapshot.playlists.distinctBy { it.key }.size == snapshot.playlists.size)
        require(snapshot.collections.distinctBy { it.key }.size == snapshot.collections.size)
        return LibrarySnapshot(snapshot.favorites.mapNotNull(::portableTrack).distinctBy { it.id },
            snapshot.playlists.mapNotNull(::portablePlaylist), snapshot.collections.mapNotNull(::portableCollection))
    }

    internal fun encode(tracks: List<MusicTrack>) = encodeSnapshot(LibrarySnapshot(tracks))

    internal fun encodeSnapshot(snapshot: LibrarySnapshot): ByteArray {
        val clean = portableSnapshot(snapshot)
        fun tracks(rows: List<MusicTrack>) = JSONArray().also { array -> rows.forEach { array.put(MeloXTrackJson.encode(it)) } }
        val playlists = JSONArray()
        clean.playlists.forEach { list ->
            playlists.put(JSONObject().put("key", list.key)
                .put("header", ImportedPlaylists.header(list.row, list.tracks.size)).put("tracks", tracks(list.tracks)))
        }
        val collections = JSONArray()
        clean.collections.forEach { group ->
            val rows = JSONArray()
            group.rows.forEach { rows.put(JSONObject(it.encode())) }
            collections.put(JSONObject().put("key", group.key).put("rows", rows))
        }
        return JSONObject().put("format", format).put("version", version).put("favorites", tracks(clean.favorites))
            .put("playlists", playlists).put("collections", collections).toString()
            .toByteArray(Charsets.UTF_8).also { require(it.size <= maxBytes) }
    }

    private fun readDocument(input: InputStream): JSONObject {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size == -1) break
            if (size == 0) throw java.io.IOException("空读取")
            require(size <= maxBytes - bytes.size()) { "资料库文件过大" }
            bytes.write(buffer, 0, size)
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        // Bound nesting before the recursive JSON parser sees an untrusted document.
        var depth = 0
        var quoted = false
        var escape = false
        for (c in text) {
            require(c != '\u0000')
            if (quoted) {
                if (escape) escape = false
                else if (c == '\\') escape = true
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '{', '[' -> require(++depth <= maxDepth)
                '}', ']' -> require(--depth >= 0)
                '\'', '/', '#', ';', '=' -> error("不支持的 JSON 语法")
            }
        }
        require(depth == 0 && !quoted)
        val parser = JSONTokener(text)
        val data = parser.nextValue() as? JSONObject ?: error("无效资料库文件")
        require(parser.nextClean() == '\u0000' && data.getString("format") in setOf(format, favoritesFormat) &&
            data.get("version") == version)
        return data
    }

    internal fun decode(input: InputStream) = decodeSnapshot(input).favorites

    internal fun decodeSnapshot(input: InputStream): LibrarySnapshot {
        val data = readDocument(input)
        var remainingRows = maxRows
        fun checkRows(rows: JSONArray) {
            require(rows.length() <= remainingRows)
            remainingRows -= rows.length()
        }
        fun tracks(rows: JSONArray): List<MusicTrack> {
            checkRows(rows)
            return (0 until rows.length()).map { index ->
                val track = requireNotNull(MeloXTrackJson.decode(rows.getJSONObject(index))) { "无效曲目" }
                requireNotNull(portableTrack(track)) { "不支持的曲目来源" }
            }
        }
        val favorites = tracks(data.getJSONArray("favorites")).distinctBy { it.id }
        if (data.getString("format") == favoritesFormat) return LibrarySnapshot(favorites)
        val lists = data.getJSONArray("playlists")
        val cards = data.getJSONArray("collections")
        require(lists.length().toLong() + cards.length() <= maxFiles)
        val playlists = (0 until lists.length()).map { index ->
            val item = lists.getJSONObject(index)
            val row = playlistRow(item.getJSONObject("header"))
            val imported = tracks(item.getJSONArray("tracks"))
            require(row.trackCount == imported.size)
            requireNotNull(portablePlaylist(TransferPlaylist(item.getString("key"), row, imported)))
        }
        val collections = (0 until cards.length()).map { index ->
            val item = cards.getJSONObject(index)
            val rows = item.getJSONArray("rows")
            checkRows(rows)
            requireNotNull(portableCollection(TransferCollection(item.getString("key"),
                (0 until rows.length()).map { SavedCard.decode(rows.getJSONObject(it).toString()) })))
        }
        require(playlists.distinctBy { it.key }.size == playlists.size && collections.distinctBy { it.key }.size == collections.size)
        return LibrarySnapshot(favorites, playlists, collections)
    }

    internal fun writeSnapshot(snapshot: LibrarySnapshot, openOutput: () -> OutputStream) {
        // Validate/encode before opening a truncating SAF stream. An invalid local snapshot
        // must not overwrite a user's existing export document.
        val bytes = encodeSnapshot(snapshot)
        openOutput().use { output ->
            output.write(bytes)
            output.flush()
        }
    }

    fun export(app: Context, openOutput: () -> OutputStream): Report {
        val favorites = MeloXUnifiedFavorites.tracks(app)
        require(favorites.size <= maxRows)
        val playlists = ImportedPlaylists.transferSnapshots(app, maxRows - favorites.size, maxFiles)
        val collections = ImportedCollections.transferSnapshots(app,
            maxRows - favorites.size - playlists.sumOf { it.tracks.size }, maxFiles - playlists.size)
        val raw = LibrarySnapshot(favorites, playlists, collections)
        val clean = portableSnapshot(raw)
        writeSnapshot(clean, openOutput)
        return Report(clean.favorites.size, favorites.size - clean.favorites.size + playlists.size - clean.playlists.size +
            collections.size - clean.collections.size, clean.playlists.size, clean.collections.sumOf { it.rows.size })
    }

    fun restore(app: Context, input: InputStream): Report {
        // Complete structural validation before any write. Individual stores publish atomically;
        // if a write fails midway, repeating this merge is safe (it is not a global transaction).
        val incoming = decodeSnapshot(input)
        val added = MeloXUnifiedFavorites.mergeTransfer(app, incoming.favorites)
        val playlists = incoming.playlists.count { ImportedPlaylists.restoreTransfer(app, it) }
        val cards = incoming.collections.sumOf { ImportedCollections.restoreTransfer(app, it) }
        return Report(added, playlists = playlists, cards = cards)
    }
}
