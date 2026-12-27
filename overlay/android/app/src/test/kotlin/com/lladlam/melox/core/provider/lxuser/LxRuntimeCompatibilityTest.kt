package com.lladlam.melox.core.provider.lxuser

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class LxRuntimeCompatibilityTest {
    @Test fun base64EncodesRawHighBitBytesOnce() {
        val raw = byteArrayOf(0, 127, 128.toByte(), 255.toByte())
        assertEquals("AH+A/w==", lxEncodeBase64(raw))
        assertArrayEquals(raw, Base64.getDecoder().decode(lxEncodeBase64(raw)))
    }

    @Test fun aesEcbUsesPkcsPaddingEvenForFullBlocks() {
        val key = ByteArray(16) { it.toByte() }
        for (raw in listOf(byteArrayOf(1, 2, 255.toByte()), ByteArray(16))) {
            val encrypted = lxEncryptAes(raw, "aes-128-ecb", key, byteArrayOf())
            assertEquals(if (raw.size < 16) 16 else 32, encrypted.size)
            val decrypted = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            }.doFinal(encrypted)
            assertArrayEquals(raw, decrypted)
        }
    }

    @Test fun sourceRecognitionSupportsDirectLxAndCommonJsWithoutGlobalThis() {
        val metadata = "/** @name Fixture @version 1 */"
        assertTrue(LxUserSourceStore.looksLikeLxMusicSource(metadata + "\nlx.on('request', () => null)"))
        assertTrue(LxUserSourceStore.looksLikeLxMusicSource(metadata + "\nmodule.exports.musicUrl = () => null"))
        assertFalse(LxUserSourceStore.looksLikeLxMusicSource(metadata + "\nconst flux = 1"))
        assertFalse(LxUserSourceStore.looksLikeLxMusicSource("lx.on('request', () => null)"))
    }
}
