package com.lladlam.melox.core.provider.lxuser

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class LxScriptInputTest {
    @Test fun acceptsUtf8DocumentAtByteLimit() {
        val value = "音源"
        assertEquals(value, readLxScriptDocument(value.byteInputStream(), maxBytes = 6))
    }

    @Test fun rejectsUnknownLengthStreamAndClosesItBeforeReadingTheWholeDocument() {
        val stream = object : ByteArrayInputStream(ByteArray(50_000)) {
            var closed = false
            override fun close() { closed = true }
        }
        assertThrows(IllegalArgumentException::class.java) { readLxScriptDocument(stream, maxBytes = 6) }
        assertTrue(stream.closed)
        assertTrue(stream.available() > 0)
    }
}
