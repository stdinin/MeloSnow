package com.lladlam.melox.core.music.provider

import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ImportedSnapshotDeviceTest {
    @Test fun committedSnapshotSurvivesOpenAndGuardFailureRollsBack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val path = File.createTempFile("import-snapshot-", ".jsonl", context.cacheDir)
        val file = AtomicFile(path)
        try {
            writeImportedLines(file, { sequenceOf("old", "重复", "重复") })
            assertEquals(listOf("old", "重复", "重复"), AtomicFile(path).openRead().bufferedReader().use { it.readLines() })
            var checks = 0
            assertThrows(IllegalStateException::class.java) {
                writeImportedLines(file, { sequenceOf("new") }) {
                    check(++checks < 2) { "account changed before publication" }
                }
            }
            assertEquals(listOf("old", "重复", "重复"), AtomicFile(path).openRead().bufferedReader().use { it.readLines() })
            writeImportedLines(file, { sequenceOf("new") })
            assertEquals(listOf("new"), AtomicFile(path).openRead().bufferedReader().use { it.readLines() })
            File(path.path + ".bak").writeText("legacy backup")
            File(path.path + ".new").writeText("uncommitted")
            deleteImportedSnapshot(file, "delete failed")
            assertFalse(file.hasSnapshotFiles())
        } finally {
            file.delete()
        }
    }
}
