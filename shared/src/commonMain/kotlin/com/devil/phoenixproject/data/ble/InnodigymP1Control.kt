package com.devil.phoenixproject.data.ble

internal enum class InnodigymP1Mode(val code: Int, val observedLoads: List<Int>) {
    Standard(0x06, listOf(60, 70, 80, 90, 100)),
    Eccentric(0x08, listOf(100)),
    Chain(0x0A, listOf(150)),
    Speed(0x0D, listOf(200)),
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
