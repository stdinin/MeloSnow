package com.lladlam.melox.core.music.provider

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ImportedSnapshotWriteTest {
    @Test fun verifyExactRowsInOrderAndRejectTruncationStaleDataAndTrailingRows() {
        val expected = listOf("第一行", "second", "second")
        confirmImportedLines("第一行\nsecond\nsecond\n".reader().buffered(), expected.asSequence())
        for (bad in listOf("第一行\nsecond\n", "first\nsecond\nsecond\n",
            "second\n第一行\nsecond\n", "第一行\nsecond\nsecond\nold\n")) {
            assertThrows(IOException::class.java) {
                confirmImportedLines(bad.reader().buffered(), expected.asSequence())
            }
        }
        confirmImportedLines("".reader().buffered(), emptySequence())
        assertThrows(IOException::class.java) {
            confirmImportedLines("stale\n".reader().buffered(), emptySequence())
        }
    }

    @Test fun snapshotEntriesRecoverAtomicBakBackupsAndIgnoreUncommittedNewFiles() {
        val dir = kotlin.io.path.createTempDirectory("melosnow-snap-entries-").toFile()
        try {
            val baseOnly = "melosnow-import-" + "a".repeat(64)
            val bakOnly = "melosnow-import-" + "b".repeat(64)
            val both = "melosnow-import-" + "c".repeat(64)
            val newOnly = "melosnow-import-" + "d".repeat(64)
            java.io.File(dir, baseOnly).writeText("base")
            java.io.File(dir, "$bakOnly.bak").writeText("backup")
            java.io.File(dir, both).apply { writeText("base"); setLastModified(1_000L) }
            java.io.File(dir, "$both.bak").apply { writeText("backup"); setLastModified(2_000L) }
            java.io.File(dir, "$newOnly.new").writeText("partial")
            java.io.File(dir, "pending-$baseOnly").writeText("checkpoint")
            java.io.File(dir, "$bakOnly.bak.bak").writeText("invalid")

            val found = snapshotEntries(dir, LibraryTransfer::playlistKey).associateBy { it.file.name }
            assertEquals(setOf(baseOnly, bakOnly, both), found.keys)
            assertEquals(java.io.File(dir, bakOnly), found.getValue(bakOnly).file)
            assertEquals(2_000L, found.getValue(both).lastModified)
        } finally {
            dir.deleteRecursively()
        }
    }
    @Test fun orphanNewAllowsRetryButUnreadableCommittedSnapshotIsNeverOverwritten() {
        val dir = kotlin.io.path.createTempDirectory("melosnow-snapshot-retry-").toFile()
        try {
            val base = java.io.File(dir, "snapshot")
            val pending = java.io.File(dir, "snapshot.new")
            val backup = java.io.File(dir, "snapshot.bak")
            val missing = { throw java.io.FileNotFoundException("fixture") }
            assertNull(readCommittedSnapshotOrNull<String>(base, missing))
            pending.writeText("uncommitted")
            assertNull(readCommittedSnapshotOrNull<String>(base, missing))
            assertEquals("uncommitted", pending.readText())
            backup.writeText("committed backup")
            assertThrows(java.io.FileNotFoundException::class.java) {
                readCommittedSnapshotOrNull<String>(base, missing)
            }
            assertEquals("committed backup", backup.readText())
            assertTrue(backup.delete())
            base.writeText("committed base")
            assertThrows(java.io.FileNotFoundException::class.java) {
                readCommittedSnapshotOrNull<String>(base, missing)
            }
            assertEquals("committed base", readCommittedSnapshotOrNull(base) { base.readText() })
            assertThrows(IOException::class.java) {
                readCommittedSnapshotOrNull<String>(base) { throw IOException("read failed") }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
