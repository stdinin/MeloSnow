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
                check(expected == null || expected == count)
                expected = count
            }
            val before = rows.size
            for (row in result.items) {
                check(row.id.sourceId == source && row.name.isNotBlank())
                rows[row.id] = row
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

    @Synchronized fun list(app: Context, kind: String) = dir(app).listFiles().orEmpty()
        .filter { it.name.startsWith(kind + "-") && !it.name.contains('.') }
        .sortedByDescending { it.lastModified() }
        .flatMap { runCatching { read(it) }.getOrDefault(emptyList()) }.distinctBy { it.id }

    // Merge by provider ID only inside a single account. Missing remote rows never remove local copies.
    internal fun merge(old: List<SavedCard>, incoming: List<SavedCard>) = (incoming + old).distinctBy { it.id }

    @Synchronized fun save(app: Context, source: SourceId, owner: String, kind: String,
        rows: List<SavedCard>, guard: () -> Unit): Int {
        guard()
        require(rows.all { it.id.sourceId == source })
        val path = File(dir(app), key(source, owner, kind))
        val previous = try { read(path) } catch (_: java.io.FileNotFoundException) { emptyList() }
        val updated = merge(previous, rows)
        if (updated == previous) return rows.size
        val dest = AtomicFile(path)
        val out = dest.startWrite()
        try {
            val writer = out.bufferedWriter()
            for (row in updated) writer.appendLine(row.encode())
            writer.flush()
            guard()
            dest.finishWrite(out)
        } catch (error: Throwable) {
            dest.failWrite(out)
            throw error
        }
        revisionState.intValue++
        return rows.size
    }
}
