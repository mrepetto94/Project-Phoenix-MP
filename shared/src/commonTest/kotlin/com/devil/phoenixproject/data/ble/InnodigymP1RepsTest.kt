package com.devil.phoenixproject.data.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class InnodigymP1RepsTest {
    private val time = TestTimeSource()
    private val reps = InnodigymP1Reps(time)

    @Test
    fun threeSetsOfTwoFromP1MaxCapture() {
        // Build 2905, Standard 4 kg per cable. The first set's second increment
        // appeared at 18:00:12.782, 5070 ms after the first idle sample.
        assertNull(idle(139, 183))
        start(139, 183)
        assertEquals(InnodigymP1Count(0, 0, true, false), active(139, 183))
        assertEquals(InnodigymP1Count(1, 1, true, true), idle(140, 184))
        time += 5070.milliseconds
        assertEquals(InnodigymP1Count(2, 2, true, true), idle(141, 185))
        time += 930.milliseconds
        assertEquals(InnodigymP1Count(2, 2, true, false), idle(141, 185))

        start(141, 185)
        assertEquals(InnodigymP1Count(1, 1, true, false), active(142, 186))
        assertEquals(InnodigymP1Count(2, 2, true, true), idle(143, 187))
        // Third start in the capture came 5203 ms after second idle.
        time += 5203.milliseconds
        start(143, 187)
        active(144, 188)
        assertEquals(InnodigymP1Count(2, 2, true, false), active(145, 189))
        idle(145, 189)
        time += 6.seconds
        assertEquals(InnodigymP1Count(2, 2, true, false), idle(145, 189))
    }

    @Test
    fun bothPhasesMustConfirmBeforeCounting() {
        start(5, 10)
        assertNull(reps.update(state(6, 11, 4, true).let { it.copy(telemetry = it.telemetry.copy(phaseTwoRaw = 2)) }))
        assertNull(idle(6, 11))
        assertNull(active(7, 12, running = false))
    }

    @Test
    fun unequalCountersStaySeparateAndResetInvalidatesEvenAboveBaseline() {
        start(5, 10)
        assertEquals(InnodigymP1Count(2, 1, true, false), active(7, 11))
        assertFalse(active(6, 12)!!.valid)
        assertFalse(idle(7, 12)!!.valid)
        start(7, 12)
        assertTrue(active(8, 13)!!.valid)
        assertFalse(idle(0, 0)!!.valid)
    }

    @Test
    fun lateMovementInvalidatesFrozenCountUntilNextStart() {
        start(5, 10)
        active(6, 11)
        idle(6, 11)
        time += 6.seconds
        assertEquals(InnodigymP1Count(1, 1, true, false), idle(6, 11))
        time += 1.seconds
        assertEquals(InnodigymP1Count(1, 1, false, false), idle(7, 12))
        start(7, 12)
        assertEquals(InnodigymP1Count(0, 0, true, false), active(7, 12))
    }

    private fun state(first: Int, second: Int, phase: Int, running: Boolean) = InnodigymP1ControlState(
        InnodigymP1Parser.WorkoutTelemetry(6, listOf(40, 40, 49, 49), listOf(first, second), phase, phase),
        mayBeRunning = running,
    )

    private fun start(first: Int, second: Int) = assertNull(reps.update(state(first, second, 2, true)))
    private fun idle(first: Int, second: Int) = reps.update(state(first, second, 2, false))
    private fun active(first: Int, second: Int, running: Boolean = true) =
        reps.update(state(first, second, 4, running))
}
