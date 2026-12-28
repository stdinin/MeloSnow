package com.lladlam.melox.core.provider.lxuser

import okio.buffer
import okio.source
import java.io.InputStream

internal const val LxMaxScriptBytes = 9_000_000L

/** Stop reading an oversized SAF document even if its provider has no known length. */
internal fun readLxScriptDocument(stream: InputStream, maxBytes: Long = LxMaxScriptBytes): String =
    stream.source().buffer().use { source ->
        require(!source.request(maxBytes + 1)) { "音乐源脚本过大（最大 9 MB）" }
        source.readUtf8()
    }
