package com.officecam.core

import java.security.SecureRandom

/** One-time pairing codes. Alphabet avoids look-alike characters (0/O, 1/I/L). */
object PairingCode {
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val LENGTH = 8
    const val TTL_MILLIS = 10 * 60 * 1000L
    private const val QR_PREFIX = "officecam:pair:"
    private val random = SecureRandom()

    fun generate(): String = buildString {
        repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    fun qrPayload(code: String) = QR_PREFIX + code

    /** Accepts a typed code (spaces/dashes, any case) or a scanned QR payload. */
    fun parse(input: String): String? {
        val trimmed = input.trim()
        val raw = if (trimmed.startsWith(QR_PREFIX, ignoreCase = true)) {
            trimmed.substring(QR_PREFIX.length)
        } else trimmed
        val code = raw.filterNot { it == '-' || it.isWhitespace() }.uppercase()
        return code.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun display(code: String) = code.chunked(4).joinToString("-")
}
