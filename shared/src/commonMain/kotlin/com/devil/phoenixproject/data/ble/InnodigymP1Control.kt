package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

internal class InnodigymP1PacedWriter(
    private val clock: TimeSource = TimeSource.Monotonic,
    private val prepare: suspend (ByteArray) -> Unit = {},
    private val write: suspend (ByteArray) -> Unit,
) {
    private var nextWrite = clock.markNow()

    suspend operator fun invoke(frame: ByteArray, valid: (() -> Boolean)? = null): Boolean {
        // VT Fit spaces the writes by about 300 ms. An immediate telemetry request after a
        // configuration write produced an acknowledgement but no telemetry on the P1 Max.
        delay(-nextWrite.elapsedNow())
        try {
            prepare(frame)
            // Recheck after the pacing delay and draining stale notifications.
            // A grant can expire or be revoked in either window.
            if (valid?.invoke() == false) return false
            write(frame)
            return true
        } finally {
            // Cancellation can race a write that has already reached the radio.
            nextWrite = clock.markNow() + 300.milliseconds
        }
    }
}

internal enum class InnodigymP1Mode(val code: Int, val allowedKg: IntRange) {
    Standard(0x06, 2..10),
    Eccentric(0x08, 10..10),
    Chain(0x0A, 15..15),
    Speed(0x0D, 20..20),
    ;

    // The value reported for each cable is ten times the kg shown on the P1 Max.
    val observedLoads = allowedKg.map { it * 10 }

    fun supportsKg(kg: Int): Boolean = kg in allowedKg
}

/** VT Fit v6 commands verified against the P1 Max capture. Loads are in protocol units. */
internal object InnodigymP1Control {
    fun configure(mode: InnodigymP1Mode, rawLoad: Int): ByteArray {
        require(rawLoad in mode.observedLoads)
        return InnodigymP1Parser.encodeRequest(
            byteArrayOf(0x05, mode.code.toByte(), (rawLoad ushr 8).toByte(), rawLoad.toByte()),
        )
    }

    fun start(): ByteArray = InnodigymP1Parser.encodeRequest(byteArrayOf(0x05, 0x04))

    fun stop(): ByteArray = InnodigymP1Parser.encodeRequest(byteArrayOf(0x05, 0x02))
}
