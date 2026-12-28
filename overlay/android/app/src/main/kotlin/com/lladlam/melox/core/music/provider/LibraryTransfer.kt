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

/** User-selected, metadata-only document. Never a session backup or a live-sync transport. */
internal object LibraryTransfer {
    private const val format = "melosnow-favorites"
    private const val version = 1
    private const val maxBytes = 16 * 1024 * 1024
    private const val maxRows = 25_000
    private const val maxDepth = 32

    data class Report(val tracks: Int, val skipped: Int = 0)

    // Local handles, private-server IDs and opaque plugin data are not portable.
    private fun portable(id: MusicResourceId): Boolean =
        (id.sourceId.value == "migu" || id.sourceId.builtIn?.let { it != MusicSource.Local && it != MusicSource.Jellyfin } == true) &&
            id.value.length <= 4096 && id.value.none(Char::isISOControl) && !id.value.contains("://")

    internal fun portableTrack(track: MusicTrack): MusicTrack? {
        if (!portable(track.id)) return null
        return track.copy(
            artists = track.artists.map { it.copy(id = it.id?.takeIf(::portable)) },
            album = track.album?.let { it.copy(id = it.id?.takeIf(::portable), artworkUrl = null) },
            artworkUrl = null, // Avoid credential-bearing artwork URLs and untrusted image requests.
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

    internal fun encode(tracks: List<MusicTrack>): ByteArray {
        require(tracks.size <= maxRows)
        val rows = JSONArray()
        tracks.mapNotNull(::portableTrack).forEach { rows.put(MeloXTrackJson.encode(it)) }
        return JSONObject().put("format", format).put("version", version).put("favorites", rows)
            .toString().toByteArray(Charsets.UTF_8).also { require(it.size <= maxBytes) }
    }

    internal fun decode(input: InputStream): List<MusicTrack> {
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
        require(parser.nextClean() == '\u0000' && data.getString("format") == format && data.get("version") == version)
        val rows = data.getJSONArray("favorites")
        require(rows.length() <= maxRows)
        return (0 until rows.length()).map { index ->
            val track = requireNotNull(MeloXTrackJson.decode(rows.getJSONObject(index))) { "无效曲目" }
            requireNotNull(portableTrack(track)) { "不支持的曲目来源" }
        }.distinctBy { it.id }
    }

    fun export(app: Context, output: OutputStream): Report {
        val tracks = MeloXUnifiedFavorites.tracks(app)
        val content = encode(tracks)
        val eligible = tracks.count { portable(it.id) }
        output.write(content)
        output.flush()
        return Report(eligible, tracks.size - eligible)
    }

    fun restore(app: Context, input: InputStream): Report {
        // Complete validation before writing the only data store.
        val tracks = decode(input)
        return Report(MeloXUnifiedFavorites.mergeTransfer(app, tracks))
    }
}
