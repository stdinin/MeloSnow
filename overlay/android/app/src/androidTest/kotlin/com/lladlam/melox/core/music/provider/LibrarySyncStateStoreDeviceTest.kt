package com.lladlam.melox.core.music.provider

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LibrarySyncStateStoreDeviceTest {
    private fun isolatedContext(): Pair<Context, File> {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File.createTempFile("melosnow-sync-state-", "").apply {
            delete()
            mkdirs()
        }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
        }
        return context to root
    }

    @Test fun deviceIdentityAndCounterSurviveReopenAndAdvancePastRemoteClock() {
        val (context, root) = isolatedContext()
        try {
            val firstId = LibrarySyncStateStore.deviceId(context)
            assertEquals(firstId, LibrarySyncStateStore.deviceId(context))
            assertEquals(1L, LibrarySyncStateStore.reserveCounter(context))
            val remote = LibrarySyncOperation(
                kind = LibraryEntityKind.FAVORITE,
                entityKey = "netease:42",
                deviceId = "remote_B002",
                counter = 9,
                modifiedAtMillis = 9_000,
                deleted = false,
                payload = """{"title":"Remote"}""",
            )
            assertEquals(10L, LibrarySyncStateStore.reserveCounter(context, listOf(remote)))
            assertEquals(11L, LibrarySyncStateStore.reserveCounter(context))
            assertEquals(firstId, LibrarySyncStateStore.deviceId(context))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun corruptExistingStateIsNotSilentlyReplaced() {
        val (context, root) = isolatedContext()
        try {
            File(root, "library-sync-state.json").writeText("""{"version":99}""")
            assertTrue(runCatching { LibrarySyncStateStore.deviceId(context) }.isFailure)
            assertEquals("""{"version":99}""", File(root, "library-sync-state.json").readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
