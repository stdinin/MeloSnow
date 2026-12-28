package com.lladlam.melox.core.music.provider

import android.util.AtomicFile
import java.io.BufferedReader
import java.io.IOException
import java.io.File

/** Verify exact committed rows, including order and the absence of stale trailing rows. */
internal fun confirmImportedLines(reader: BufferedReader, expected: Sequence<String>) {
    for (line in expected) {
        if (reader.readLine() != line) throw IOException("本机导入保存校验失败，请重试")
    }
    if (reader.readLine() != null) throw IOException("本机导入保存校验失败，请重试")
}

/** AtomicFile.finishWrite may log sync/rename failures rather than throw to the caller.
 * Sync explicitly, then reopen and check content before reporting success or advancing a checkpoint.
 * The caller supplies a repeatable sequence to avoid constructing a second large snapshot in memory.
 */
internal fun writeImportedLines(file: AtomicFile, lines: () -> Sequence<String>, guard: () -> Unit = {}) {
    guard()
    val output = file.startWrite()
    try {
        val writer = output.bufferedWriter(Charsets.UTF_8)
        for (line in lines()) writer.appendLine(line)
        writer.flush()
        output.fd.sync()
        guard()
        file.finishWrite(output)
    } catch (failure: Throwable) {
        file.failWrite(output)
        throw failure
    }
    // Outside the rollback block: finishWrite has already closed and committed the stream.
    file.openRead().bufferedReader(Charsets.UTF_8).use { confirmImportedLines(it, lines()) }
}


/** An inaccessible existing AtomicFile is different from a missing snapshot. */
internal fun AtomicFile.hasSnapshotFiles(): Boolean = baseFile.exists() ||
    File(baseFile.path + ".bak").exists() || File(baseFile.path + ".new").exists()

internal data class SnapshotEntry(val file: File, val lastModified: Long)

/**
 * Enumerates committed AtomicFile base files, including crash-interrupted `.bak` backups
 * that [AtomicFile.openRead] can restore automatically, while ignoring uncommitted `.new` files.
 */
internal fun snapshotEntries(directory: File, validKey: (String) -> Boolean): List<SnapshotEntry> {
    val modifiedByKey = linkedMapOf<String, Long>()
    for (entry in directory.listFiles().orEmpty()) {
        if (!entry.isFile) continue
        val key = entry.name.removeSuffix(".bak")
        if (!validKey(key)) continue
        val stamp = entry.lastModified()
        val previous = modifiedByKey[key]
        if (previous == null || stamp > previous) modifiedByKey[key] = stamp
    }
    return modifiedByKey.entries.map { (key, stamp) -> SnapshotEntry(File(directory, key), stamp) }
}
