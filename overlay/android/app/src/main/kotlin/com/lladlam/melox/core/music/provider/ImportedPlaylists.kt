package com.lladlam.melox.core.music.provider

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.mutableIntStateOf
import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** One private snapshot per platform/account/list. No cookies or writable playlist grants. */
internal object ImportedPlaylists {
    private const val prefix = "melosnow-import-"
    private val revisionState = mutableIntStateOf(0)
    val revision get() = revisionState.intValue

    fun owns(row: MusicPlaylistSummary?) = row != null && row.id.sourceId.builtIn == MusicSource.Local &&
        row.id.value.startsWith(prefix) && row.id.value.removePrefix(prefix).matches(Regex("[a-f0-9]{64}"))

    fun key(account: String, original: MusicResourceId): String {
        require(account.isNotBlank())
        val identity = org.json.JSONArray().put(original.sourceId.value).put(account).put(original.value)
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toString().toByteArray())
        return prefix + digest.joinToString("") { "%02x".format(it) }
    }

    internal fun existingIds(owner: String, rows: List<MusicPlaylistSummary>, stored: Set<String>) =
        rows.filter { key(owner, it.id) in stored }.map { it.id }.toSet()

    @Synchronized
    fun existingIds(app: Context, owner: String, rows: List<MusicPlaylistSummary>) =
        existingIds(owner, rows, directory(app).list().orEmpty().toSet())

    private fun directory(app: Context) = File(app.noBackupFilesDir, "imported-playlists")
    private fun file(app: Context, key: String) = AtomicFile(File(directory(app), key))

    /** Only digests of selected IDs are persisted, never names, tokens, or destination accounts. */
    private fun batch(app: Context, source: SourceId, account: String) =
        file(app, "pending-" + key(account, MusicResourceId(source, "batch")))

    internal fun selectPending(rows: List<MusicPlaylistSummary>, account: String, saved: Set<String>) =
        rows.map { it.id }.filterTo(linkedSetOf()) { key(account, it) in saved }

    @Synchronized
    fun pending(app: Context, source: SourceId, account: String, rows: List<MusicPlaylistSummary>): Set<MusicResourceId> {
        val saved = try {
            batch(app, source, account).openRead().bufferedReader().use { it.readLines().toSet() }
        } catch (_: java.io.IOException) { return emptySet() }
        return selectPending(rows, account, saved)
    }

    @Synchronized
    fun checkpoint(app: Context, source: SourceId, account: String, keys: List<String>) {
        val dest = batch(app, source, account)
        if (keys.isEmpty()) {
            dest.delete()
            return
        }
        val output = dest.startWrite()
        try {
            val writer = output.bufferedWriter()
            for (digest in keys) writer.appendLine(digest)
            writer.flush()
            dest.finishWrite(output)
        } catch (failure: Throwable) {
            dest.failWrite(output)
            throw failure
        }
    }

    internal fun header(row: MusicPlaylistSummary, count: Int) = JSONObject()
        .put("source", row.id.sourceId.value).put("id", row.id.value)
        .put("title", row.title).put("cover", row.artworkUrl).put("description", row.description)
        .put("creator", row.creatorName).put("count", count)

    internal fun summary(key: String, header: JSONObject): MusicPlaylistSummary {
        val platform = requireNotNull(SourceId.parse(header.getString("source")))
        return MusicPlaylistSummary(
            MusicResourceId(MusicSource.Local, key), header.getString("title"),
            artworkUrl = header.optString("cover").ifBlank { null },
            creatorName = listOf(platform.displayName, header.optString("creator")).filter { it.isNotBlank() }.joinToString(" · "),
            description = header.optString("description").ifBlank { null },
            trackCount = header.getInt("count"), isEditable = false,
        )
    }

    @Synchronized
    fun list(app: Context): List<MusicPlaylistSummary> = directory(app).listFiles().orEmpty()
        .filter { it.name.startsWith(prefix) && it.name.length == prefix.length + 64 }
        .sortedByDescending { it.lastModified() }.mapNotNull { entry ->
            try {
                AtomicFile(entry).openRead().bufferedReader().use { summary(entry.name, JSONObject(it.readLine())) }
            } catch (_: Exception) { null }
        }

    @Synchronized
    fun remove(app: Context, row: MusicPlaylistSummary, expectedRevision: Int) {
        require(owns(row))
        check(revision == expectedRevision) { "歌单已更新，请重新选择" }
        val target = file(app, row.id.value)
        target.delete()
        check(!target.baseFile.exists()) { "未能移除本机副本" }
        revisionState.intValue++
    }

    @Synchronized
    fun tracks(app: Context, row: MusicPlaylistSummary): List<MusicTrack> {
        require(owns(row))
        return file(app, row.id.value).openRead().bufferedReader().use { reader ->
            val meta = JSONObject(reader.readLine())
            val tracks = reader.lineSequence().map { requireNotNull(MeloXTrackJson.decode(JSONObject(it))) }.toList()
            check(tracks.size == meta.getInt("count"))
            tracks
        }
    }

    // Compare in order, one row at a time. A count alone cannot detect reordering or edits.
    internal fun unchanged(reader: java.io.BufferedReader, row: MusicPlaylistSummary, tracks: List<MusicTrack>): Boolean {
        if (reader.readLine() != header(row, tracks.size).toString()) return false
        for (track in tracks) {
            if (reader.readLine() != encodeTrack(track)) return false
        }
        return reader.readLine() == null
    }

    internal fun encodeTrack(track: MusicTrack): String =
        MeloXTrackJson.encode(track.copy(persistenceExtras = null)).toString()

    @Synchronized
    fun save(app: Context, account: String, row: MusicPlaylistSummary, tracks: List<MusicTrack>, checkCurrent: () -> Unit) {
        checkCurrent()
        val dest = file(app, key(account, row.id))
        val same = try {
            dest.openRead().bufferedReader().use { unchanged(it, row, tracks) }
        } catch (_: java.io.FileNotFoundException) { false }
        checkCurrent()
        if (same) return
        val output = dest.startWrite()
        try {
            val writer = output.bufferedWriter()
            writer.appendLine(header(row, tracks.size).toString())
            for (track in tracks) {
                check(track.id.sourceId == row.id.sourceId && track.title.isNotBlank())
                writer.appendLine(encodeTrack(track))
            }
            writer.flush()
            checkCurrent()
            dest.finishWrite(output)
        } catch (failure: Throwable) {
            dest.failWrite(output)
            throw failure
        }
        revisionState.intValue++
    }
}

/** Preserve repeated tracks within a page. Reject looping pages and partial reads before publishing. */
internal suspend fun readImportPages(row: MusicPlaylistSummary, current: () -> Boolean,
    load: suspend (Int) -> MusicPlaylistDetail): List<MusicTrack> {
    val tracks = mutableListOf<MusicTrack>()
    val seen = hashSetOf<List<MusicResourceId>>()
    var total: Long? = null
    val listedCount = row.trackCount?.takeIf { it >= 0 }?.toLong()
    // Bound even distinct, endlessly populated pages from a broken provider.
    for (page in 1..500) {
        currentCoroutineContext().ensureActive()
        check(current())
        val part = load(page)
        currentCoroutineContext().ensureActive()
        check(current() && part.summary.id == row.id)
        part.total?.let { count ->
            check(count >= 0 && (total == null || total == count)) { "歌单曲目数量不一致，请重试" }
            total = count
        }
        val ids = part.tracks.map { it.id }
        check(ids.all { it.sourceId == row.id.sourceId })
        check(ids.isEmpty() || seen.add(ids)) { "歌单分页重复，请重试" }
        tracks += part.tracks
        val more = part.hasMore ?: ((total ?: listedCount)?.let { tracks.size.toLong() < it } ?: (ids.size == 50))
        if (!more) {
            val expected = total ?: listedCount
            check(expected == null || expected == tracks.size.toLong()) { "歌单尚未完整加载" }
            return tracks
        }
        check(ids.isNotEmpty()) { "歌单分页中断，请重试" }
    }
    error("歌单页数超出本机导入上限")
}
