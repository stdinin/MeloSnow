package com.lladlam.melox.core.provider.kugou

import com.lladlam.melox.core.music.model.ProviderTrackMetadata
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import org.json.JSONObject

/** Retain only variants advertised by a positive size and a corresponding file hash. */
internal fun lxKugouQualityVariants(row: JSONObject): Map<String, ProviderTrackMetadata.KugouVariant> =
    buildMap {
        for ((label, prefix) in listOf("128k" to "", "320k" to "HQ", "flac" to "SQ", "flac24bit" to "Res")) {
            val lower = prefix.lowercase()
            val separator = if (prefix.isEmpty()) "" else "_"
            val hash = if (prefix.isEmpty()) {
                kugouFirstString(row, "FileHash", "Hash", "hash", "filehash")
            } else {
                kugouFirstString(row, "${prefix}FileHash", "${lower}filehash", "${lower}${separator}filehash", "${lower}${separator}hash")
            }
            val size = kugouFirstLong(row, "${prefix}FileSize", "${lower}filesize", "${lower}${separator}filesize")
            if (hash.isBlank() || size <= 0L) continue
            put(label, ProviderTrackMetadata.KugouVariant(hash.uppercase(), size))
        }
    }

private val albumHighlight = Regex("</?em(?:\\s+[^>]*)?>", RegexOption.IGNORE_CASE)
private val albumEntity = Regex("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|[a-zA-Z]+);")
private val albumEntities = mapOf(
    "nbsp" to " ", "amp" to "&", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">",
    "middot" to "·", "mdash" to "—", "ndash" to "–", "hellip" to "…", "rsquo" to "’",
    "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "copy" to "©", "reg" to "®",
)

/** The search service decorates matching substrings and returns HTML-escaped text. */
internal fun cleanLxKugouAlbumName(value: String): String =
    albumEntity.replace(albumHighlight.replace(value, "")) { match ->
        val entity = match.groupValues[1]
        if (!entity.startsWith("#")) {
            albumEntities[entity.lowercase()] ?: match.value
        } else {
            val code = if (entity.startsWith("#x", ignoreCase = true)) {
                entity.drop(2).toIntOrNull(16)
            } else {
                entity.drop(1).toIntOrNull()
            }
            if (code == null || code !in 1..0x10FFFF || code in 0xD800..0xDFFF) match.value
            else String(Character.toChars(code))
        }
    }.replace('\u00a0', ' ').trim()

/** Public search cards include ordered singer names and their original catalog IDs. */
internal fun lxKugouSearchArtists(
    row: JSONObject,
    source: MusicSource,
    fallback: List<MusicArtistRef>,
): List<MusicArtistRef> {
    val singers = row.optJSONArray("Singers") ?: return fallback
    return (0 until singers.length()).mapNotNull { index ->
        val singer = singers.optJSONObject(index) ?: return@mapNotNull null
        val name = cleanLxKugouAlbumName(kugouFirstString(singer, "name", "Name"))
            .takeIf(String::isNotBlank) ?: return@mapNotNull null
        val id = kugouFirstLong(singer, "id", "ID", "SingerID").takeIf { it > 0L }
            ?.let { MusicResourceId(source, it.toString()) }
        MusicArtistRef(id = id, name = name)
    }.distinctBy { it.id?.value ?: it.name }.ifEmpty { fallback }
}
