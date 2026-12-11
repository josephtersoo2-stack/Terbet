package com.terbet.core.security

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

object Sha256Util {
    fun hex(input: String): String = hex(input.toByteArray(StandardCharsets.UTF_8))

    fun hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    fun verifyHex(payload: String, expectedHex: String): Boolean {
        val actual = hex(payload).lowercase().toByteArray(StandardCharsets.UTF_8)
        val expected = expectedHex.trim().lowercase().toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(actual, expected)
    }
}
