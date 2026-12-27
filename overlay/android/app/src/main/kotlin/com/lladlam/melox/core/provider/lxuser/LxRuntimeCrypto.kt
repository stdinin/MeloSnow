package com.lladlam.melox.core.provider.lxuser

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The LX bridge transports bytes, not a Latin-1 String re-encoded as UTF-8. */
internal fun lxEncodeBase64(data: ByteArray): String = Base64.getEncoder().encodeToString(data)

/** LX desktop's createCipheriv uses PKCS padding by default, including ECB. */
internal fun lxEncryptAes(data: ByteArray, mode: String, key: ByteArray, iv: ByteArray): ByteArray {
    val transformation = when (mode) {
        "aes-128-cbc" -> "AES/CBC/PKCS5Padding"
        "aes-128-ecb" -> "AES/ECB/PKCS5Padding"
        else -> throw IllegalArgumentException("Unsupported AES mode: $mode")
    }
    return Cipher.getInstance(transformation).apply {
        if (mode == "aes-128-cbc") {
            // Preserve the previous host's bounded-IV compatibility behavior.
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv.copyOf(16)))
        } else {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        }
    }.doFinal(data)
}
