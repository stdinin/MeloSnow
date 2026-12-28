package com.lladlam.melox.core.music.provider

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Durable local identity and Lamport clock. A reserved counter is never reused after a crash. */
internal object LibrarySyncStateStore {
    private const val FILE_NAME = "library-sync-state.json"
    private const val VERSION = 1

    private data class State(val deviceId: String, val counter: Long) {
        fun encode() = JSONObject()
            .put("version", VERSION)
            .put("deviceId", deviceId)
            .put("counter", counter)
            .toString()
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, FILE_NAME))

    private fun read(file: AtomicFile): State {
        val json = file.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        require(json.getInt("version") == VERSION) { "不支持的本机同步状态版本" }
        val state = State(json.getString("deviceId"), json.getLong("counter"))
        require(state.deviceId.matches(Regex("[A-Za-z0-9_-]{8,80}")) && state.counter >= 0) {
            "本机同步状态损坏"
        }
        return state
    }

    private fun loadOrCreate(file: AtomicFile): State {
        return try {
            read(file)
        } catch (missing: FileNotFoundException) {
            if (file.hasSnapshotFiles()) throw missing
            State(UUID.randomUUID().toString().replace("-", ""), 0L).also { save(file, it) }
        }
    }

    private fun save(file: AtomicFile, state: State) {
        writeImportedLines(file, { sequenceOf(state.encode()) })
    }

    @Synchronized
    fun deviceId(context: Context): String = loadOrCreate(file(context)).deviceId

    /**
     * Persist the increment before returning it. Gaps are safe; reusing a counter is not.
     * Callers must only create the matching operation after this method succeeds.
     */
    @Synchronized
    fun reserveCounter(context: Context, observed: Collection<LibrarySyncOperation> = emptyList()): Long {
        val target = file(context)
        val previous = loadOrCreate(target)
        val next = LibrarySyncProtocol.nextCounter(observed, previous.counter)
        save(target, previous.copy(counter = next))
        return next
    }
}
