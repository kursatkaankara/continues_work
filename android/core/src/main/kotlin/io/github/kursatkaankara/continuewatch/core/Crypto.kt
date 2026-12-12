package io.github.kursatkaankara.continuewatch.core

import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Pairing code rules (protocol §1). */
object PairingCode {
    const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    const val LENGTH = 20
    private val random = SecureRandom()

    fun generate(): String = buildString {
        repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /** Returns the canonical code or null when the input is not a valid code. */
    fun normalize(input: String): String? {
        val s = input.filterNot { it.isWhitespace() || it == '-' }.uppercase(Locale.ROOT)
        if (s.length != LENGTH) return null
        if (s.any { it !in ALPHABET }) return null
        return s
    }

    fun format(code: String): String = code.chunked(5).joinToString("-")

    fun pairingUri(code: String): String = "cwatch://pair?code=$code"

    /** Accepts a scanned QR payload (cwatch://pair?code=...) or a typed code. */
    fun fromScan(text: String): String? {
        val t = text.trim()
        if (t.startsWith("cwatch://", ignoreCase = true)) {
            val query = t.substringAfter('?', "")
            for (part in query.split('&')) {
                val k = part.substringBefore('=')
                val v = URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
                if (k == "code") return normalize(v)
            }
            return null
        }
        return normalize(t)
    }
}

/** Key/topic derivation and the AES-GCM envelope (protocol §2, §3). */
class ChannelCrypto(code: String) {
    val key: ByteArray = sha256("cwsync-v1-key|$code")
    val topicId: String = sha256("cwsync-v1-topic|$code").toHex().take(32)
    val topicBase: String = "cwsync/v1/$topicId"

    fun seal(plaintext: ByteArray, nonce: ByteArray = randomNonce()): ByteArray {
        require(nonce.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        val ct = cipher.doFinal(plaintext)
        return byteArrayOf(VERSION) + nonce + ct
    }

    fun open(envelope: ByteArray): ByteArray? {
        if (envelope.size < 1 + 12 + 16 || envelope[0] != VERSION) return null
        return try {
            val nonce = envelope.copyOfRange(1, 13)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.doFinal(envelope, 13, envelope.size - 13)
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val VERSION: Byte = 1
        private val random = SecureRandom()

        fun randomNonce(): ByteArray = ByteArray(12).also { random.nextBytes(it) }

        fun sha256(s: String): ByteArray =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun String.hexToBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
