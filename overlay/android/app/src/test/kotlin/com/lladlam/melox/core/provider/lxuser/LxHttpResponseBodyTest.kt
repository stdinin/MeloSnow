package com.lladlam.melox.core.provider.lxuser

import okhttp3.MediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class LxHttpResponseBodyTest {
    @Test fun exactLimitPreservesBinaryBytes() {
        val expected = byteArrayOf(0, 0x80.toByte(), 0xff.toByte())
        expected.toResponseBody().use { assertArrayEquals(expected, it.readLxResponseBytes(3)) }
    }

    @Test fun declaredOversizeIsRejectedWithoutReading() {
        val body = streamBody(50_000) { _, _ -> error("must not read a declared oversize response") }
        body.use { assertThrows(IOException::class.java) { it.readLxResponseBytes(100) } }
    }

    @Test fun unknownLengthStopsAfterBoundedReadAhead() {
        var consumed = 0
        val body = streamBody(-1) { buffer, requested ->
            val length = minOf(requested.toInt(), 32)
            consumed += length
            buffer.write(ByteArray(length))
            length.toLong()
        }
        body.use { assertThrows(IOException::class.java) { it.readLxResponseBytes(100) } }
        assertTrue(consumed in 101..132)
    }

    private fun streamBody(length: Long, read: (Buffer, Long) -> Long): ResponseBody =
        object : ResponseBody() {
            private val stream = object : Source {
                override fun read(sink: Buffer, byteCount: Long) = read.invoke(sink, byteCount)
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()
            override fun contentType(): MediaType? = null
            override fun contentLength() = length
            override fun source() = stream
        }
}
