package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Parser
import com.devil.phoenixproject.data.ble.P1_SET_LIMIT_SECONDS
import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class P1WorkoutStateTest {
    private val time = TestTimeSource()
    private var wallTime = 1_000_000L
    private val sent = mutableListOf<InnodigymP1Action>()
    private val stop = InnodigymP1Action.Stop
    private val trial = InnodigymP1Action.StartAt(20)
    private val start = InnodigymP1Action.StartSet(80, physicalStopVerified = true)
    private val standard = InnodigymP1Mode.Standard

    private fun reading(
        kg: Int = 8,
        phase: Int = 2,
        moving: Boolean = phase == 4,
        armed: Boolean = true,
        stopping: Boolean = false,
        reps: Int = 0,
        processed: InnodigymP1Action? = null,
    ) = InnodigymP1ControlState(
        telemetry = InnodigymP1Parser.WorkoutTelemetry(
            standard.code, listOf(kg * 10, kg * 10, 49, 49), listOf(reps, reps), phase, phase,
        ),
        mayBeRunning = moving,
        processed = processed,
        setArmed = armed,
        stopping = stopping,
    )

    private fun workout(plan: Routine? = null, rest: Int = 60) =
        P1WorkoutState(plan, rest, time) { wallTime }

    private fun P1WorkoutState.tap(action: InnodigymP1Action) = issue(action) { sent.add(it) }

    private fun routine() = Routine(
        id = "pull", name = "Pull B", createdAt = 0L,
        exercises = listOf(
            RoutineExercise(
                id = "row", exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                orderIndex = 0, weightPerCableKg = 8f, setReps = listOf(10, 8),
                setRestSeconds = listOf(90, 120),
            ),
        ),
    )

    @Test fun trialNeedsPhysicalConfirmationAndOnlyConfirmedManualStopUnlocksTraining() {
        val s = workout()
        s.observe(reading(kg = 2, armed = false))
        s.checkStop(8)
        s.manualReview()
        assertNull(s.review)
        s.tap(trial)
        s.physicalReady = true
        s.tap(start)
        s.tap(InnodigymP1Action.StartAt(20, extended = true))
        s.tap(InnodigymP1Action.Configure(standard, 80))
        assertTrue(sent.isEmpty())
        s.tap(trial)
        assertEquals(10, s.limit)
        assertTrue(s.active)
        s.observe(reading(kg = 2, phase = 4, armed = false))
        time += 10.seconds
        s.observe(reading(kg = 2, armed = false, processed = trial))
        assertTrue(s.checking)
        assertTrue(s.checkFailed)
        assertNull(s.review)
        assertNull(s.prepareSave(1))
        time += 6.seconds
        s.observe(reading(kg = 2, armed = false))
        s.physicalReady = true
        s.tap(trial)
        s.observe(reading(kg = 2, phase = 4, armed = false))
        s.tap(stop)
        s.observe(reading(kg = 2, phase = 4, armed = false, stopping = true))
        assertTrue(s.active)
        s.observe(reading(kg = 2, processed = trial))
        assertFalse(s.checking)
        assertFalse(s.checkFailed)
        assertEquals(8, s.preferredKg)
        assertEquals(0, s.saved)
        assertNull(s.review)
        assertEquals(listOf(trial, trial, stop), sent)
    }

    @Test fun fullStartRequiresBothGatesMatchingLoadAndAcceptedQueue() {
        val s = workout()
        s.observe(reading())
        s.tap(start)
        s.physicalReady = true
        s.observe(reading(armed = false))
        s.tap(start)
        s.observe(reading(kg = 7))
        s.tap(start)
        s.observe(reading())
        s.tap(start.copy(physicalStopVerified = false))
        s.issue(start) { false }
        assertFalse(s.active)
        assertNull(s.pending)
        assertTrue(sent.isEmpty())
        s.tap(start)
        s.tap(start)
        assertTrue(s.active)
        assertEquals(P1_SET_LIMIT_SECONDS, s.limit)
        assertEquals(listOf<InnodigymP1Action>(start), sent)
        s.tap(stop)
        s.observe(reading(processed = start))
        assertNull(s.review)
        assertNull(s.pending)
        assertFalse(s.active)
    }

    @Test fun freeSetUsesConfirmedDurationAndStartsRestFromIdleEvenAcrossSlowSave() {
        val s = workout()
        s.observe(reading())
        s.physicalReady = true
        s.tap(start)
        s.observe(reading(moving = true))
        assertNotNull(s.timerStart)
        time += 1.seconds
        s.observe(reading(phase = 4))
        time += 28.seconds
        s.tap(stop)
        s.observe(reading(phase = 4, stopping = true, reps = 8))
        assertTrue(s.active)
        assertNull(s.review)
        assertNull(s.prepareSave(8))
        s.observe(reading(reps = 8, processed = start))
        assertTrue(assertNotNull(s.review).measured)
        assertNull(s.prepareSave(8))
        time += 5.seconds
        s.observe(reading(reps = 9))
        assertEquals(9, s.count?.first)
        assertNull(s.prepareSave(8))
        time += 1.seconds
        s.observe(reading(reps = 9))
        val draft = assertNotNull(s.prepareSave(8))
        assertEquals(8, draft.reps)
        assertEquals(8, draft.kgPerCable)
        assertEquals(28_000L, draft.durationMs)
        assertEquals(1_000_000L, draft.endedAtMs)
        wallTime = 0L
        time += 3.seconds
        s.finishSave(draft, success = true)
        val rest = assertNotNull(s.recovery)
        assertSame(draft, rest.last)
        assertEquals(51, rest.left())
        s.tap(start)
        s.manualReview()
        assertNull(s.review)
        time += 51.seconds
        assertEquals(0, rest.left())
        s.finishRest(rest)
        assertNull(s.recovery)
        assertEquals(listOf(start, stop), sent)
    }

    @Test fun saveFailureKeepsFrozenIdentityAndRetryAdvancesTheRoutineOnlyOnce() {
        val s = workout(routine())
        s.observe(reading())
        s.manualReview()
        s.setLoad(standard, 3)
        assertEquals(8, s.plan?.current?.kg)
        assertNull(s.prepareSave(0))
        assertNull(s.prepareSave(1_000))
        val draft = assertNotNull(s.prepareSave(7))
        assertNull(s.prepareSave(8))
        s.finishSave(draft, success = false)
        s.discardReview()
        assertNotNull(s.review)
        assertEquals(0, s.saved)
        assertEquals(0, s.plan?.index)
        assertNull(s.recovery)
        val retry = assertNotNull(s.prepareSave(7))
        assertSame(draft, retry)
        time += 12.seconds
        s.finishSave(retry, success = true)
        s.finishSave(retry, success = true)
        assertEquals(1, s.saved)
        assertEquals(1, s.plan?.index)
        assertEquals(78, assertNotNull(s.recovery).left())
        assertNull(s.pendingDraft)
        assertNull(s.prepareSave(7))
        assertTrue(sent.isEmpty())
    }

    @Test fun restAdjustmentCannotBeUndoneByAnOldTimerAndTheLastSetHasNoRest() {
        val s = workout(routine())
        s.observe(reading())
        s.manualReview()
        s.finishSave(assertNotNull(s.prepareSave(9)), true)
        val initial = assertNotNull(s.recovery)
        time += 10.seconds
        s.adjustRest(15)
        s.finishRest(initial)
        assertEquals(95, assertNotNull(s.recovery).left())
        s.adjustRest(-15)
        assertEquals(80, assertNotNull(s.recovery).left())
        s.adjustRest(-100)
        assertNull(s.recovery)
        s.manualReview()
        s.finishSave(assertNotNull(s.prepareSave(7)), true)
        assertNull(s.plan?.current)
        s.physicalReady = true
        s.tap(start)
        s.manualReview()
        assertNull(s.review)
        assertEquals(2, s.saved)
        assertNull(s.recovery)
        assertTrue(sent.isEmpty())
    }

    @Test fun bodyweightAllowsManualLoggingButNoMachineCommand() {
        val body = RoutineExercise(
            id = "squat", exercise = Exercise("Squat", "Legs"), orderIndex = 0,
            weightPerCableKg = 0f, setReps = listOf(12),
        )
        val s = workout(routine().copy(exercises = listOf(body)))
        s.observe(reading())
        s.physicalReady = true
        s.tap(start)
        s.tap(InnodigymP1Action.Configure(standard, 20))
        s.checkStop(8)
        assertFalse(s.checking)
        assertTrue(sent.isEmpty())
        s.manualReview()
        val draft = assertNotNull(s.prepareSave(10))
        assertNull(draft.kgPerCable)
        assertNull(draft.mode)
        assertEquals(10, draft.reps)
    }

    @Test fun delayedConfirmationNeverRestartsAnExpiredRest() {
        val s = workout(rest = 20)
        s.observe(reading())
        s.manualReview()
        time += 22.seconds
        s.finishSave(assertNotNull(s.prepareSave(9)), true)
        assertNull(s.recovery)
        assertEquals(1, s.saved)
        assertTrue(sent.isEmpty())
    }

    @Test fun observedTwentyKgCanBeLoggedButNeverArmedOrStarted() {
        val s = workout()
        val live = reading(kg = 20)
        s.observe(live)
        assertFalse(live.canStart)
        s.physicalReady = true
        s.tap(InnodigymP1Action.StartSet(200, physicalStopVerified = true))
        s.checkStop(20)
        assertFalse(s.checking)
        assertTrue(sent.isEmpty())
        s.manualReview()
        val draft = assertNotNull(s.prepareSave(8))
        assertEquals(20, draft.kgPerCable)
        assertEquals(0L, draft.durationMs)
        assertEquals(8, draft.reps)
        assertTrue(sent.isEmpty())
        val other = workout()
        other.observe(reading(kg = 19))
        other.manualReview()
        assertNull(other.review)
    }

    @Test fun losingAnIdleLinkDoesNotLatchAReleaseWarning() {
        val s = workout()
        s.observe(reading())
        s.disconnect()
        assertFalse(s.releaseUnconfirmed)
        s.observe(reading())
        assertTrue(s.ready)
    }

    @Test fun losingAStopInProgressRequiresPhysicalConfirmation() {
        val s = workout()
        s.observe(reading())
        s.physicalReady = true
        s.tap(start)
        s.observe(reading(phase = 4))
        s.tap(stop)
        s.observe(reading(phase = 4, stopping = true))
        s.disconnect()
        s.observe(reading(processed = stop))
        assertTrue(s.releaseUnconfirmed)
        assertNull(s.review)
        assertFalse(s.ready)
    }

    @Test fun interruptedEffortCannotBecomeHistoryOrResumeAfterReconnect() {
        val s = workout(routine())
        s.observe(reading())
        s.physicalReady = true
        s.tap(start)
        s.observe(reading(phase = 4, reps = 7))
        time += 35.seconds
        s.disconnect()
        assertTrue(s.releaseUnconfirmed)
        s.disconnect()
        s.observe(reading(armed = true))
        assertTrue(s.releaseUnconfirmed)
        assertNull(s.machine)
        assertFalse(s.physicalReady)
        assertFalse(s.active)
        assertNull(s.review)
        assertNull(s.timerStart)
        assertNull(s.count)
        assertNull(s.prepareSave(7))
        s.observe(reading(armed = false, processed = start))
        s.tap(start)
        assertNull(s.review)
        assertEquals(0, s.saved)
        assertEquals(0, s.plan?.index)
        assertEquals(listOf<InnodigymP1Action>(start), sent)
    }
}
