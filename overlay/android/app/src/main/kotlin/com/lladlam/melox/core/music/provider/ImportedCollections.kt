package com.lladlam.melox.core.music.provider

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.mutableIntStateOf
import com.lladlam.melox.core.music.model.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File

internal data class SavedCard(val id: MusicResourceId, val name: String, val image: String?, val subtitle: String?) {
    fun encode() = JSONObject().put("source", id.sourceId.value).put("id", id.value)
        .put("name", name).put("image", image).put("subtitle", subtitle).toString()
    companion object {
        fun decode(line: String): SavedCard {
            val row = JSONObject(line)
            val source = requireNotNull(SourceId.parse(row.getString("source")))
            return SavedCard(MusicResourceId(source, row.getString("id")), row.getString("name"),
                row.opt("image") as? String, row.opt("subtitle") as? String)
        }
    }
}

internal object ImportedCollections {
    private val revisionState = mutableIntStateOf(0)
    val revision get() = revisionState.intValue
    private fun dir(app: Context) = File(app.noBackupFilesDir, "imported-collections")
    fun key(source: SourceId, owner: String, kind: String): String {
        require(kind == "albums" || kind == "artists")
        return kind + "-" + ImportedPlaylists.key(owner, MusicResourceId(source, kind))
    }

    suspend fun collect(source: SourceId, guard: () -> Unit,
        read: suspend (Int) -> MusicPage<SavedCard>): List<SavedCard> {
        val rows = linkedMapOf<MusicResourceId, SavedCard>()
        var expected: Long? = null
        for (page in 1..500) {
            currentCoroutineContext().ensureActive()
            guard()
            val result = read(page)
            currentCoroutineContext().ensureActive()
            guard()
            check(result.page == page)
            result.total?.let { count ->
                checkImportedRowCount(count)
                check(expected == null || expected == count)
                expected = count
            }
            val before = rows.size
            checkImportedRowCount(result.items.size.toLong())
            for (row in result.items) {
                check(row.id.sourceId == source && row.name.isNotBlank())
                rows[row.id] = row
                checkImportedRowCount(rows.size.toLong())
            }
            if (!result.hasMore) {
                check(expected == null || rows.size.toLong() == expected)
                return rows.values.toList()
            }
            check(rows.size > before) { "平台未返回下一页" }
        }
        error("收藏条目超出本机导入上限")
    }

    private fun read(file: File) = AtomicFile(file).openRead().bufferedReader().useLines { lines ->
        lines.map(SavedCard::decode).toList()
    }

    @Synchronized fun list(app: Context, kind: String) = snapshotEntries(dir(app)) {
        it.startsWith("$kind-") && LibraryTransfer.collectionKey(it)
    }.sortedByDescending { it.lastModified }
        .flatMap { runCatching { read(it.file) }.getOrDefault(emptyList()) }.distinctBy { it.id }

    // Merge by provider ID only inside a single account. Missing remote rows never remove local copies.
    internal fun merge(old: List<SavedCard>, incoming: List<SavedCard>) = (incoming + old).distinctBy { it.id }

    @Synchronized fun transferSnapshots(app: Context, rowLimit: Int, fileLimit: Int): List<TransferCollection> {
        val files = snapshotEntries(dir(app), LibraryTransfer::collectionKey).sortedBy { it.file.name }
        require(files.size <= fileLimit)
        var remaining = rowLimit
        return files.map { entry ->
            val rows = AtomicFile(entry.file).openRead().bufferedReader().useLines {
                it.map { line ->
                    require(remaining-- > 0)
                    SavedCard.decode(line)
                }.toList()
            }
            TransferCollection(entry.file.name, rows)
        }
    }

    @Synchronized fun restoreTransfer(app: Context, incoming: TransferCollection): Int {
        require(LibraryTransfer.collectionKey(incoming.key))
        if (incoming.rows.isEmpty()) return 0
        val path = File(dir(app), incoming.key)
        val dest = AtomicFile(path)
        val previous = readCommittedSnapshotOrNull(path) { read(path) }.orEmpty()
        val source = incoming.rows.first().id.sourceId
        require((previous + incoming.rows).all { it.id.sourceId == source }) { "收藏快照标识冲突" }
        val updated = (previous + incoming.rows).distinctBy { it.id }
        if (updated == previous) return 0
        require(updated.size <= LibraryTransfer.maxRows)
        writeImportedLines(dest, { updated.asSequence().map(SavedCard::encode) })
        revisionState.intValue++
        return updated.size - previous.size
    }

    @Synchronized fun save(app: Context, source: SourceId, owner: String, kind: String,
        rows: List<SavedCard>, guard: () -> Unit): Int {
        guard()
        checkImportedRowCount(rows.size.toLong())
        require(rows.all { it.id.sourceId == source && it.name.isNotBlank() })
        val path = File(dir(app), key(source, owner, kind))
        val previous = readCommittedSnapshotOrNull(path) { read(path) }.orEmpty()
        require(previous.all { it.id.sourceId == source }) { "收藏快照标识冲突" }
        val updated = merge(previous, rows)
        checkImportedRowCount(updated.size.toLong())
        guard()
        if (updated == previous) return rows.size
        val dest = AtomicFile(path)
        writeImportedLines(dest, { updated.asSequence().map(SavedCard::encode) }, guard)
        revisionState.intValue++
        return rows.size
    }
}
