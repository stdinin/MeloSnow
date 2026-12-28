package com.lladlam.melox.core.provider.lxuser

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LxSourceFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun writesCompleteScriptsWithUniqueIdsAndDoesNotOverwrite() {
        val directory = File(temp.root, "sources")
        val files = LxSourceFiles(directory)
        val ids = List(1000) { LxSourceFiles.newId() }
        assertEquals(ids.size, ids.toSet().size)
        val id = ids.first()
        files.write(id, "测试 script")
        assertEquals("测试 script", files.read(id))
        assertThrows(IllegalStateException::class.java) { files.write(id, "replacement") }
        assertEquals("测试 script", files.read(id))
        assertEquals(listOf("$id.js"), directory.list()!!.toList())
    }

    @Test fun pruneOnlyRemovesUnlistedManagedFilesIncludingOldVersionIds() {
        val dir = temp.newFolder()
        val files = LxSourceFiles(dir)
        val kept = LxSourceFiles.newId()
        val dropped = LxSourceFiles.newId()
        val legacy = "user_api_123456789_888"
        files.write(kept, "kept")
        files.write(dropped, "old")
        files.write(legacy, "legacy orphan")
        File(dir, "unrelated.js").writeText("untouched")
        assertEquals(setOf(dropped, legacy), files.pruneUnlisted(setOf(kept)))
        assertNull(files.read(dropped))
        assertNull(files.read(legacy))
        assertEquals("kept", files.read(kept))
        assertEquals("untouched", File(dir,"unrelated.js").readText())
        assertTrue(files.pruneUnlisted(setOf(kept)).isEmpty())
    }

    @Test fun blocksPathTraversalAndOversizedExistingBody() {
        val dir = temp.newFolder()
        val outside = File(temp.root, "outside.js").apply { writeText("private") }
        val files = LxSourceFiles(dir)
        assertNull(files.read("../outside"))
        files.remove("../outside")
        assertTrue(outside.exists())
        assertThrows(IllegalArgumentException::class.java) { files.write("../outside", "bad") }
        val id = LxSourceFiles.newId()
        java.io.RandomAccessFile(File(dir,"$id.js"), "rw").use { it.setLength(LxMaxScriptBytes + 1) }
        assertThrows(IllegalArgumentException::class.java) { files.read(id) }
    }
}
