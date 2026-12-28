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
}
