package com.lladlam.melox.core.provider.lxuser

import org.junit.Assert.*
import org.junit.Test

class LxSourceInstallPlanTest {
    private fun record(id: String, enabled: Boolean = true) =
        LxUserSourceRecord(id, LxUserScriptMetadata(name = id), enabled)

    @Test fun replacesOneRecordWithoutReorderingOrEnablingIt() {
        val old = listOf(record("first"), record("old", false), record("last"))
        val result = planLxSourceInstall(old, record("new"), "old", 3)
        assertEquals(listOf("first","new","last"), result.retained.map { it.id })
        assertFalse(result.record.enabled)
        assertEquals("new", result.record.metadata.name)
        assertEquals("old", old[1].id)
    }

    @Test fun missingTargetOrDuplicateIdCannotOverwriteOldRecords() {
        val old = listOf(record("old"))
        assertThrows(IllegalArgumentException::class.java) { planLxSourceInstall(old, record("new"), "missing", 20) }
        assertThrows(IllegalArgumentException::class.java) { planLxSourceInstall(old, record("old"), "old", 20) }
        assertEquals(listOf(record("old")), old)
    }

    @Test fun brandNewImportRespectsExistingRetentionPolicy() {
        val old = listOf(record("first"), record("second"))
        assertEquals(listOf("second","third"), planLxSourceInstall(old, record("third"), null, 2).retained.map { it.id })
    }
}
