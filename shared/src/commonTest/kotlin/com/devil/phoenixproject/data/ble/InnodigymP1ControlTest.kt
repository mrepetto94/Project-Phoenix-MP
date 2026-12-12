package com.devil.phoenixproject.data.ble

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals

class InnodigymP1ControlTest {
    @Test
    fun standardLoadMatchesAllCapturedFramesIncludingEscapedChecksum() {
        val frames = listOf(
            20 to "f50a0005060014364bfa",
            30 to "f50a000506001eaf2bfa",
            40 to "f50a00050600282f4efa",
            50 to "f50a00050600321b12fa",
            60 to "f50a000506003c1d8ffa",
            70 to "f50a0005060046c758fa",
            80 to "f50a00050600501d44fa",
            90 to "f50a000506005a8424fa",
            100 to "f50b000506006475f00cfa",
        )
        for ((load, wire) in frames) {
            assertContentEquals(wire.hexToByteArray(), InnodigymP1Control.configure(InnodigymP1Mode.Standard, load))
        }
    }

    @Test
    fun supportedKgMatchCapturedWholeKilogramsPerCable() {
        for ((mode, range) in listOf(
            InnodigymP1Mode.Standard to 2..10,
            InnodigymP1Mode.Eccentric to 10..10,
            InnodigymP1Mode.Chain to 15..15,
            InnodigymP1Mode.Speed to 20..20,
        )) {
            assertEquals(range, mode.allowedKg)
            assertEquals(range.toList(), (0..75).filter(mode::supportsKg))
            assertEquals(range.map { it * 10 }, mode.observedLoads)
        }
        assertFailsWith<IllegalArgumentException> { InnodigymP1Control.configure(InnodigymP1Mode.Standard, 25) }
    }

    @Test
    fun otherModesMatchTheCapturedDefaultForEachMode() {
        assertContentEquals("f50a000508006405b4fa".hexToByteArray(), InnodigymP1Control.configure(InnodigymP1Mode.Eccentric, 100))
        assertContentEquals("f50a00050a00969965fa".hexToByteArray(), InnodigymP1Control.configure(InnodigymP1Mode.Chain, 150))
        assertContentEquals("f50a00050d00c8be12fa".hexToByteArray(), InnodigymP1Control.configure(InnodigymP1Mode.Speed, 200))
    }

    @Test
    fun doesNotEncodeUnverifiedLoadsAndModeCombinations() {
        assertFailsWith<IllegalArgumentException> { InnodigymP1Control.configure(InnodigymP1Mode.Standard, 110) }
        assertFailsWith<IllegalArgumentException> { InnodigymP1Control.configure(InnodigymP1Mode.Standard, -1) }
        assertFailsWith<IllegalArgumentException> { InnodigymP1Control.configure(InnodigymP1Mode.Speed, 100) }
    }

    @Test
    fun startAndStopMatchBothObservedTransitions() {
        assertContentEquals("f50800050499c2fa".hexToByteArray(), InnodigymP1Control.start())
        assertContentEquals("f508000502eee2fa".hexToByteArray(), InnodigymP1Control.stop())
    }
}
