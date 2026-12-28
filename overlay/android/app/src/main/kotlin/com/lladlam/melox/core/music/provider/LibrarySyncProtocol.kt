package com.lladlam.melox.core.music.provider

import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned, metadata-only change protocol for future peer-to-peer library sync.
 *
 * This is deliberately transport- and storage-agnostic. It does not start a server,
 * discover peers, or mutate the current library. Callers must persist the device ID
 * and next Lamport counter, exchange envelopes, then apply the winning operations.
 */
internal enum class LibraryEntityKind(val wireValue: String) {
    FAVORITE("favorite"),
    PLAYLIST("playlist"),
    ALBUM("album"),
    ARTIST("artist");

    companion object {
        fun parse(value: String) = values().firstOrNull { it.wireValue == value }
            ?: error("不支持的同步数据类型")
    }
}

internal data class LibrarySyncOperation(
    val kind: LibraryEntityKind,
    val entityKey: String,
    val deviceId: String,
    val counter: Long,
    val modifiedAtMillis: Long,
    val deleted: Boolean,
    /** A validated JSON object string; null for tombstones. Credentials must never be included. */
    val payload: String?,
) {
    init {
        require(entityKey.isNotBlank() && entityKey.length <= MAX_KEY_LENGTH)
        require(deviceId.matches(DEVICE_ID_PATTERN))
        require(counter > 0)
        require(modifiedAtMillis >= 0)
        if (deleted) require(payload == null)
        else {
            requireNotNull(payload)
            require(payload.toByteArray(Charsets.UTF_8).size <= MAX_PAYLOAD_BYTES)
            val parsed = JSONObject(payload)
            requireSafePayload(parsed)
        }
    }

    private fun requireSafePayload(value: JSONObject) {
        val forbidden = setOf("cookie", "cookies", "token", "accesstoken", "refreshtoken",
            "password", "authorization", "credential", "credentials", "session", "secret",
            "playbackurl", "previewurl", "lrcurl", "mrcurl", "trcurl", "privatelibraryscope",
            "playlistwritescope")
        val keys = value.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(key.lowercase().filter(Char::isLetterOrDigit) !in forbidden) {
                "同步载荷包含禁止的凭据或设备专属字段"
            }
            when (val child = value.opt(key)) {
                is JSONObject -> requireSafePayload(child)
                is JSONArray -> for (index in 0 until child.length()) {
                    val item = child.opt(index)
                    if (item is JSONObject) requireSafePayload(item)
                }
            }
        }
    }

    internal fun identity() = "${kind.wireValue}:$entityKey"

    internal fun toJson() = JSONObject()
        .put("kind", kind.wireValue)
        .put("key", entityKey)
        .put("device", deviceId)
        .put("counter", counter)
        .put("modifiedAt", modifiedAtMillis)
        .put("deleted", deleted)
        .put("payload", payload ?: JSONObject.NULL)

    companion object {
        fun fromJson(row: JSONObject): LibrarySyncOperation {
            val deleted = row.getBoolean("deleted")
            val rawPayload = row.opt("payload")
            val payload = if (rawPayload == null || rawPayload == JSONObject.NULL) null else rawPayload as? String
                ?: error("同步数据载荷格式错误")
            return LibrarySyncOperation(
                kind = LibraryEntityKind.parse(row.getString("kind")),
                entityKey = row.getString("key"),
                deviceId = row.getString("device"),
                counter = row.getLong("counter"),
                modifiedAtMillis = row.getLong("modifiedAt"),
                deleted = deleted,
                payload = payload,
            )
        }
    }
}

internal data class LibrarySyncEnvelope(
    val deviceId: String,
    val createdAtMillis: Long,
    val operations: List<LibrarySyncOperation>,
) {
    init {
        require(deviceId.matches(DEVICE_ID_PATTERN))
        require(createdAtMillis >= 0)
        require(operations.size <= MAX_OPERATIONS)
        require(operations.all { it.deviceId == deviceId })
        // A device must not emit two different operations at the same logical clock.
        require(operations.map { it.counter }.distinct().size == operations.size)
    }

    fun encode(): ByteArray {
        val rows = JSONArray()
        operations.forEach { rows.put(it.toJson()) }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("device", deviceId)
            .put("createdAt", createdAtMillis)
            .put("operations", rows)
            .toString()
            .toByteArray(Charsets.UTF_8)
            .also { require(it.size <= MAX_ENVELOPE_BYTES) { "同步文件过大" } }
    }

    companion object {
        fun decode(bytes: ByteArray): LibrarySyncEnvelope {
            require(bytes.isNotEmpty() && bytes.size <= MAX_ENVELOPE_BYTES) { "同步文件大小无效" }
            val root = JSONObject(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString())
            require(root.getString("format") == FORMAT && root.getInt("version") == VERSION) {
                "不支持的同步协议版本"
            }
            val rows = root.getJSONArray("operations")
            require(rows.length() <= MAX_OPERATIONS) { "同步操作数量超限" }
            val operations = (0 until rows.length()).map { LibrarySyncOperation.fromJson(rows.getJSONObject(it)) }
            return LibrarySyncEnvelope(
                deviceId = root.getString("device"),
                createdAtMillis = root.getLong("createdAt"),
                operations = operations,
            )
        }
    }
}

internal object LibrarySyncProtocol {
    /**
     * Merge by entity identity. Lamport counter wins; device ID is the stable tie-breaker
     * for concurrent edits. Tombstones participate in the same ordering and are retained,
     * so an old snapshot cannot resurrect an item merely because it is absent locally.
     */
    fun merge(
        local: Collection<LibrarySyncOperation>,
        remote: Collection<LibrarySyncOperation>,
    ): List<LibrarySyncOperation> {
        val winners = linkedMapOf<String, LibrarySyncOperation>()
        (local + remote).forEach { candidate ->
            val key = candidate.identity()
            val current = winners[key]
            if (current == null) {
                winners[key] = candidate
            } else {
                if (current.counter == candidate.counter && current.deviceId == candidate.deviceId) {
                    require(current == candidate) { "同一设备的同步时钟出现冲突" }
                }
                if (compare(candidate, current) > 0) winners[key] = candidate
            }
        }
        return winners.values.sortedWith(compareBy<LibrarySyncOperation>({ it.kind.wireValue }, { it.entityKey }))
    }

    /** Next local Lamport value must exceed every observed operation. */
    fun nextCounter(observed: Collection<LibrarySyncOperation>, localCounter: Long): Long {
        require(localCounter >= 0)
        val maxObserved = observed.maxOfOrNull { it.counter } ?: 0L
        val current = maxOf(localCounter, maxObserved)
        check(current < Long.MAX_VALUE) { "同步逻辑时钟已耗尽" }
        return current + 1L
    }

    private fun compare(left: LibrarySyncOperation, right: LibrarySyncOperation): Int =
        compareValuesBy(left, right, LibrarySyncOperation::counter, LibrarySyncOperation::deviceId)
}

private const val FORMAT = "melosnow-library-sync"
private const val VERSION = 1
private const val MAX_OPERATIONS = 10_000
private const val MAX_KEY_LENGTH = 1_024
private const val MAX_PAYLOAD_BYTES = 256 * 1_024
private const val MAX_ENVELOPE_BYTES = 8 * 1_024 * 1_024
private val DEVICE_ID_PATTERN = Regex("[A-Za-z0-9_-]{8,80}")
