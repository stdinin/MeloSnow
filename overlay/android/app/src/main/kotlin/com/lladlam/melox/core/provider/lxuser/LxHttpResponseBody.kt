package com.lladlam.melox.core.provider.lxuser

import okhttp3.ResponseBody
import java.io.IOException

internal const val LxMaxHttpResponseBytes = 8L * 1024 * 1024

/** The LX callback owns an in-memory response. Limit both known and streamed lengths. */
internal fun ResponseBody.readLxResponseBytes(limit: Long = LxMaxHttpResponseBytes): ByteArray {
    if (contentLength() > limit) throw IOException("LX HTTP response exceeds the size limit")
    val buffered = source()
    if (buffered.request(limit + 1)) throw IOException("LX HTTP response exceeds the size limit")
    return buffered.readByteArray()
}
