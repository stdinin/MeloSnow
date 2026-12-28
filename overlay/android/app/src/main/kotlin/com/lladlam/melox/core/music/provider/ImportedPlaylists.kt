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
        existingIds(owner, rows, snapshotEntries(directory(app), LibraryTransfer::playlistKey).mapTo(hashSetOf()) { it.file.name })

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
            check(!dest.baseFile.exists() && !File(dest.baseFile.path + ".new").exists() &&
                !File(dest.baseFile.path + ".bak").exists()) { "未能清除导入进度" }
            return
        }
        writeImportedLines(dest, { keys.asSequence() })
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
    fun list(app: Context): List<MusicPlaylistSummary> = snapshotEntries(directory(app), LibraryTransfer::playlistKey)
        .sortedByDescending { it.lastModified }.mapNotNull { entry ->
            try {
                AtomicFile(entry.file).openRead().bufferedReader().use { summary(entry.file.name, JSONObject(it.readLine())) }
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

    /** Share only existing imported snapshots; never pending account operations. */
    @Synchronized
    fun transferSnapshots(app: Context, rowLimit: Int, fileLimit: Int): List<TransferPlaylist> {
        val files = snapshotEntries(directory(app), LibraryTransfer::playlistKey).sortedBy { it.file.name }
        require(files.size <= fileLimit)
        var remaining = rowLimit
        return files.map { entry ->
            readTransferPlaylist(AtomicFile(entry.file), entry.file.name, remaining).also {
                remaining -= it.tracks.size
            }
        }
    }

    private fun readTransferPlaylist(dest: AtomicFile, key: String, limit: Int): TransferPlaylist =
        dest.openRead().bufferedReader().use { reader ->
            val meta = JSONObject(requireNotNull(reader.readLine()))
            val row = LibraryTransfer.playlistRow(meta)
            val count = meta.getInt("count")
            require(count in 0..limit)
            val tracks = List(count) {
                requireNotNull(MeloXTrackJson.decode(JSONObject(requireNotNull(reader.readLine()))))
            }
            require(reader.readLine() == null && tracks.all { it.id.sourceId == row.id.sourceId })
            TransferPlaylist(key, row, tracks)
        }

    @Synchronized
    fun restoreTransfer(app: Context, incoming: TransferPlaylist): Boolean {
        require(LibraryTransfer.playlistKey(incoming.key))
        val dest = file(app, incoming.key)
        val hadSnapshot = dest.hasSnapshotFiles()
        val old = try {
            readTransferPlaylist(dest, incoming.key, LibraryTransfer.maxRows)
        } catch (missing: java.io.FileNotFoundException) {
            if (hadSnapshot || dest.hasSnapshotFiles()) throw missing
            null
        }
        // A key may be imported without a local account login, but it is never a write grant.
        // Reject an inconsistent key instead of replacing another source's existing list.
        require(old == null || old.row.id == incoming.row.id) { "歌单快照标识冲突" }
        val row = old?.row ?: incoming.row
        val tracks = appendMissingOccurrences(old?.tracks.orEmpty(), incoming.tracks)
        if (old != null && tracks == old.tracks) return false
        require(tracks.size <= LibraryTransfer.maxRows)
        writeImportedLines(dest, {
            sequenceOf(header(row, tracks.size).toString()) + tracks.asSequence().map(::encodeTrack)
        })
        revisionState.intValue++
        return true
    }

    @Synchronized
    fun save(app: Context, account: String, row: MusicPlaylistSummary, tracks: List<MusicTrack>, checkCurrent: () -> Unit) {
        checkCurrent()
        val dest = file(app, key(account, row.id))
        val same = try {
            dest.openRead().bufferedReader().use { unchanged(it, row, tracks) }
        } catch (_: java.io.FileNotFoundException) { false }
        checkCurrent()
        if (same) return
        check(tracks.all { it.id.sourceId == row.id.sourceId && it.title.isNotBlank() })
        writeImportedLines(dest, {
            sequenceOf(header(row, tracks.size).toString()) + tracks.asSequence().map(::encodeTrack)
        }, checkCurrent)
        revisionState.intValue++
    }

    /**
     * Renames a local imported playlist copy without modifying any remote platform playlist.
     * Original platform `source` and `id` remain preserved in the snapshot header.
     */
    @Synchronized
    fun renameLocal(app: Context, row: MusicPlaylistSummary, newTitle: String, expectedRevision: Int): MusicPlaylistSummary {
        require(owns(row))
        val cleanTitle = newTitle.trim()
        require(cleanTitle.isNotEmpty() && cleanTitle.length <= 200) { "歌单名称不能为空且不超过 200 字" }
        check(revision == expectedRevision) { "歌单已更新，请重新选择" }
        val dest = file(app, row.id.value)
        val existing = readTransferPlaylist(dest, row.id.value, LibraryTransfer.maxRows)
        val renamedMeta = existing.row.copy(title = cleanTitle)
        if (renamedMeta.title == existing.row.title) return summary(row.id.value, header(renamedMeta, existing.tracks.size))
        writeImportedLines(dest, {
            sequenceOf(header(renamedMeta, existing.tracks.size).toString()) + existing.tracks.asSequence().map(::encodeTrack)
        })
        revisionState.intValue++
        return summary(row.id.value, header(renamedMeta, existing.tracks.size))
    }

    /** Removes one track at [trackIndex] from a local imported playlist copy; remote playlist stays untouched. */
    @Synchronized
    fun removeTrackLocal(app: Context, row: MusicPlaylistSummary, trackIndex: Int, expectedRevision: Int): Int {
        require(owns(row))
        check(revision == expectedRevision) { "歌单已更新，请重试" }
        val dest = file(app, row.id.value)
        val existing = readTransferPlaylist(dest, row.id.value, LibraryTransfer.maxRows)
        require(trackIndex in existing.tracks.indices) { "曲目位置无效" }
        val updated = existing.tracks.toMutableList().apply { removeAt(trackIndex) }
        writeImportedLines(dest, {
            sequenceOf(header(existing.row, updated.size).toString()) + updated.asSequence().map(::encodeTrack)
        })
        revisionState.intValue++
        return updated.size
    }

    /** Reorders a track inside a local imported playlist copy; remote playlist stays untouched. */
    @Synchronized
    fun reorderTrackLocal(app: Context, row: MusicPlaylistSummary, fromIndex: Int, toIndex: Int, expectedRevision: Int) {
        require(owns(row))
        check(revision == expectedRevision) { "歌单已更新，请重试" }
        val dest = file(app, row.id.value)
        val existing = readTransferPlaylist(dest, row.id.value, LibraryTransfer.maxRows)
        require(fromIndex in existing.tracks.indices) { "曲目起点无效" }
        val boundedTarget = toIndex.coerceIn(0, existing.tracks.lastIndex)
        if (fromIndex == boundedTarget) return
        val updated = existing.tracks.toMutableList()
        val moved = updated.removeAt(fromIndex)
        updated.add(boundedTarget, moved)
        writeImportedLines(dest, {
            sequenceOf(header(existing.row, updated.size).toString()) + updated.asSequence().map(::encodeTrack)
        })
        revisionState.intValue++
    }

    /** Appends missing tracks to a local imported playlist copy; preserves original platform source integrity. */
    @Synchronized
    fun addTracksLocal(app: Context, row: MusicPlaylistSummary, incoming: List<MusicTrack>, expectedRevision: Int): Int {
        require(owns(row))
        check(revision == expectedRevision) { "歌单已更新，请重试" }
        if (incoming.isEmpty()) return 0
        val dest = file(app, row.id.value)
        val existing = readTransferPlaylist(dest, row.id.value, LibraryTransfer.maxRows)
        require(incoming.all { it.id.sourceId == existing.row.id.sourceId && it.title.isNotBlank() }) {
            "仅支持向本机歌单副本追加同来源曲目"
        }
        val updated = appendMissingOccurrences(existing.tracks, incoming)
        val added = updated.size - existing.tracks.size
        if (added <= 0) return 0
        require(updated.size <= LibraryTransfer.maxRows)
        writeImportedLines(dest, {
            sequenceOf(header(existing.row, updated.size).toString()) + updated.asSequence().map(::encodeTrack)
        })
        revisionState.intValue++
        return added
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


/** Add only missing occurrences; keep the local metadata, order and intentional repeats. */
internal fun appendMissingOccurrences(local: List<MusicTrack>, incoming: List<MusicTrack>): List<MusicTrack> {
    val counts = local.groupingBy { it.id }.eachCount().toMutableMap()
    return local + incoming.filter { track ->
        val remaining = counts[track.id] ?: 0
        if (remaining > 0) {
            counts[track.id] = remaining - 1
            false
        } else true
    }
}
