package com.officecam.core

/** Exponential backoff used when a WebRTC session drops. */
class ReconnectPolicy(private val baseMillis: Long = 1_000, private val maxMillis: Long = 30_000) {
    var attempts = 0
        private set

    fun nextDelayMillis(): Long {
        val delay = (baseMillis shl attempts.coerceAtMost(16)).coerceAtMost(maxMillis)
        attempts++
        return delay
    }

    fun reset() {
        attempts = 0
    }
}
