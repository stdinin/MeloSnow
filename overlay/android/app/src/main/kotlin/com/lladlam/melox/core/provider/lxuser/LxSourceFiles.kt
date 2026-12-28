package com.lladlam.melox.core.provider.lxuser

import java.io.File
import java.util.UUID

/** File lifecycle for internally managed source records; never follows arbitrary IDs outside the store. */
internal class LxSourceFiles(private val directory: File) {
    companion object {
        private val safeId = Regex("[A-Za-z0-9_-]{1,128}")
        private val generatedId = Regex("user_api_(?:[0-9]+_[0-9]+|[0-9a-f]{32})")
        fun newId(): String = "user_api_" + UUID.randomUUID().toString().replace("-", "")
    }

    private fun file(id: String): File? = id.takeIf(safeId::matches)?.let { File(directory, "$it.js") }

    /** Publish a complete script; a failed write must not leave a partially imported body. */
    fun write(id: String, source: String) {
        val target = requireNotNull(file(id)) { "Invalid LX source ID" }
        check(directory.isDirectory || directory.mkdirs()) { "Unable to create LX source directory" }
        check(!target.exists()) { "LX source ID already exists" }
        val staged = File.createTempFile(".lx-import-", ".tmp", directory)
        try {
            staged.writeText(source, Charsets.UTF_8)
            check(staged.renameTo(target)) { "Unable to publish LX source file" }
        } finally {
            staged.delete()
        }
    }

    fun read(id: String): String? = file(id)?.takeIf(File::isFile)?.inputStream()?.let { readLxScriptDocument(it) }

    fun remove(id: String) { file(id)?.delete() }

    /** Reclaim old managed files after the new record list is published; never touch foreign files. */
    fun pruneUnlisted(retained: Set<String>): Set<String> {
        val orphaned = directory.listFiles().orEmpty().mapNotNull { candidate ->
            candidate.name.takeIf { it.endsWith(".js") }?.removeSuffix(".js")
                ?.takeIf { generatedId.matches(it) && it !in retained && candidate.isFile }
        }.toSet()
        orphaned.forEach(::remove)
        return orphaned
    }
}
