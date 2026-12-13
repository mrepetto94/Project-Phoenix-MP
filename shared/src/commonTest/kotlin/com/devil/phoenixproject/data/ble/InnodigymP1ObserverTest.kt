package com.devil.phoenixproject.data.ble

import kotlin.test.*

class InnodigymP1ObserverTest {
    private val observer = InnodigymP1Observer()
    private var elapsed = 0L
    private fun report(phase: Int, reps: Int, b: Int = reps, load: Int = 200, wait: Long = 400) {
        elapsed += wait
        observer.sample(InnodigymP1Parser.WorkoutTelemetry(
            6, listOf(load, load, 49, 49), listOf(reps, b), phase, phase,
        ), elapsed)
    }

    @Test fun aPhysicalStartUsesOnlyAnIdleBaselineAndTheLastSettledCount() {
        report(4, 15)
        assertNull(observer.set)
        repeat(2) { report(2, 15) }
        report(4, 16)
        report(4, 22)
        report(2, 22)
        assertFalse(observer.idle)
        report(2, 22)
        assertEquals(7, observer.set?.reps)
        assertFalse(observer.set!!.settled)
        repeat(13) { report(2, 23) }
        assertFalse(observer.set!!.settled)
        repeat(3) { report(2, 23) }
        assertTrue(observer.set!!.settled)
        assertEquals(8, observer.set?.reps)
        assertEquals(20, observer.set?.load?.kg)
        report(4, 24)
        assertEquals(1, observer.set?.reps)
        assertEquals(2, observer.set?.serial)
    }

    @Test fun droppedOrOverlappingEffortsAreNotJoined() {
        repeat(2) { report(2, 10) }
        report(4, 11)
        report(4, 12, wait = 3000)
        assertNull(observer.set)
        repeat(2) { report(2, 15) }
        report(4, 19)
        repeat(2) { report(2, 19) }
        report(4, 20)
        assertNull(observer.set)
        observer.reset()
        assertFalse(observer.idle)
        assertNull(observer.load)
    }

    @Test fun conflictingCablesCounterResetAndChangingLoadAreNotAConfirmedResult() {
        repeat(2) { report(2, 5) }
        report(4, 8, 9)
        assertNull(observer.set?.reps)
        report(4, 4, load = 80)
        assertNull(observer.set?.load)
        assertFalse(observer.set!!.valid)
        repeat(22) { report(2, 10) }
        assertNull(observer.set?.reps)
    }
}
