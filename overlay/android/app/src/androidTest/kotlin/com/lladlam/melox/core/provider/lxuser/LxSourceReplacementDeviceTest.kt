package com.lladlam.melox.core.provider.lxuser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Isolate all script files and preferences from the installed user's profile. No script is executed. */
class LxSourceReplacementDeviceTest {
    @Test fun replacementPublishesNewIdentityPreservesOrderAndLeavesOldBodyOnInvalidInput() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val suffix = UUID.randomUUID().toString()
        val root = File(base.cacheDir, "lx-replacement-$suffix").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences("$name-$suffix", mode)
        }
        fun script(name: String, version: Int) = """
            /**
             * @name $name
             * @version $version
             */
            lx.on("request", () => null)
        """.trimIndent()
        try {
            val first = LxUserSourceStore.import(context, script("first", 1))
            val old = LxUserSourceStore.import(context, script("old", 1))
            val last = LxUserSourceStore.import(context, script("last", 1))
            LxUserSourceStore.setEnabled(context, old.id, false)
            assertThrows(IllegalArgumentException::class.java) { LxUserSourceStore.replace(context, old.id, "invalid") }
            assertEquals(script("old", 1), LxUserSourceStore.script(context, old.id))
            val new = LxUserSourceStore.replace(context, old.id, script("old", 2))
            assertNotEquals(old.id, new.id)
            assertFalse(new.enabled)
            assertEquals("2", new.metadata.version)
            assertEquals(listOf(first.id, new.id, last.id), LxUserSourceStore.list(context).map { it.id })
            assertNull(LxUserSourceStore.script(context, old.id))
            assertEquals(script("old", 2), LxUserSourceStore.script(context, new.id))
        } finally {
            LxUserSourceStore.list(context).forEach { LxUserSourceStore.remove(context, it.id) }
            base.deleteSharedPreferences("melox_lx_user_sources-$suffix")
            root.deleteRecursively()
        }
    }
}
