package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class InnodigymP1EnduranceTest {
    private val start = InnodigymP1Control.start().toHexString()
    private val stop = InnodigymP1Control.stop().toHexString()

    // Like the iPhone capture, both load feedback fields stay at 49 even during phase 4.
    private fun sample(phase: Int, load: Int = 40) = InnodigymP1Parser.WorkoutTelemetry(
        InnodigymP1Mode.Standard.code, listOf(load, load, 49, 49), listOf(139, 183), phase, phase,
    )

    @Test
    fun threeSetsHaveIndependentDeadlinesAndNeverRestartDuringRest() = runTest {
        val actions = Channel<InnodigymP1Action>(Channel.CONFLATED)
        val writes = mutableListOf<Pair<Long, String>>()
        val states = mutableListOf<InnodigymP1ControlState>()
        val session = launch {
            runInnodigymP1Control(
                sample(2), actions,
                { writes.add(testScheduler.currentTime to it.toHexString()) },
                { sample(if (writes.lastOrNull()?.second == start) 4 else 2) },
                { states.add(it) },
            )
        }
        repeat(3) { index ->
            actions.send(InnodigymP1Action.StartAt(40))
            advanceTimeBy(9_999)
            assertTrue(states.last().mayBeRunning)
            assertFalse(states.last().canStart)
            assertEquals(index * 2 + 1, writes.size)
            advanceTimeBy(1)
            runCurrent()
            assertTrue(states.last().canStart)
            assertEquals(index * 20_000L + 10_000L to stop, writes.last())
            advanceTimeBy(10_000)
            assertEquals(index * 2 + 2, writes.size)
        }
        actions.close()
        session.join()
        assertEquals(
            listOf(0L to start, 10_000L to stop, 20_000L to start, 30_000L to stop, 40_000L to start, 50_000L to stop),
            writes,
        )
    }

    @Test
    fun cancellationDuringSecondSetAttemptsStopEvenIfWriteStalls() = runTest {
        val actions = Channel<InnodigymP1Action>(Channel.CONFLATED)
        val writes = mutableListOf<String>()
        val session = launch {
            runInnodigymP1Control(
                sample(2), actions,
                {
                    writes.add(it.toHexString())
                    if (writes.size == 4) awaitCancellation()
                },
                { sample(if (writes.lastOrNull() == start) 4 else 2) },
                {},
            )
        }
        actions.send(InnodigymP1Action.StartAt(40))
        advanceTimeBy(20_000)
        actions.send(InnodigymP1Action.StartAt(40))
        advanceTimeBy(5_000)
        session.cancelAndJoin()
        assertEquals(listOf(start, stop, start, stop), writes)
        assertEquals(25_750L, testScheduler.currentTime)
    }

    @Test
    fun missingTelemetryAfterDeadlineNeverPublishesAnIdleConfirmation() = runTest {
        val actions = Channel<InnodigymP1Action>(1)
        actions.send(InnodigymP1Action.StartAt(40))
        val writes = mutableListOf<String>()
        val states = mutableListOf<InnodigymP1ControlState>()
        assertFailsWith<IllegalStateException> {
            runInnodigymP1Control(
                sample(2), actions,
                { writes.add(it.toHexString()) },
                {
                    if (writes.lastOrNull() == stop) awaitCancellation()
                    sample(if (writes.isEmpty()) 2 else 4)
                },
                { states.add(it) },
            )
        }
        assertEquals(12_500L, testScheduler.currentTime)
        assertEquals(listOf(start, stop, stop), writes)
        assertTrue(states.last().mayBeRunning)
        assertFalse(states.last().canConfigure)
    }

    @Test
    fun idlePollBoundaryDoesNotSwallowAStopCommand() = runTest {
        val actions = Channel<InnodigymP1Action>(Channel.CONFLATED)
        val writes = mutableListOf<String>()
        launch(start = CoroutineStart.UNDISPATCHED) {
            delay(300)
            actions.send(InnodigymP1Action.Stop)
            delay(300)
            actions.close()
        }
        runInnodigymP1Control(sample(2), actions, { writes.add(it.toHexString()) }, { sample(2) }, {})
        assertEquals(listOf(stop), writes)
    }

    @Test
    fun explicitTrialAtTwoKgHasAFifteenSecondDeadline() = runTest {
        assertEquals(listOf(0L to start, 15_000L to stop), trial(20, extended = true))
    }

    @Test
    fun twoKgWithoutOptInKeepsTheTenSecondDeadline() = runTest {
        assertEquals(listOf(0L to start, 10_000L to stop), trial(20, extended = false))
    }

    @Test
    fun stopInterruptsTheExtendedTrialAfterTwelveSeconds() = runTest {
        assertEquals(listOf(0L to start, 12_000L to stop), trial(20, extended = true, stopAt = 12_000L))
    }

    @Test
    fun extendedTrialRejectsEveryHigherSupportedWeight() = runTest {
        for (kg in InnodigymP1Mode.Standard.allowedKg.filter { it > 2 }) {
            assertTrue(trial(kg * 10, extended = true).isEmpty(), "Unexpected command at $kg kg")
        }
    }

    private suspend fun TestScope.trial(load: Int, extended: Boolean, stopAt: Long? = null): List<Pair<Long, String>> {
        val actions = Channel<InnodigymP1Action>(Channel.CONFLATED)
        actions.send(InnodigymP1Action.StartAt(load, extended = extended))
        val writes = mutableListOf<Pair<Long, String>>()
        val origin = testScheduler.currentTime
        launch {
            if (stopAt != null) {
                delay(stopAt)
                actions.send(InnodigymP1Action.Stop)
            }
            delay(17_000L - (stopAt ?: 0L))
            actions.close()
        }
        runInnodigymP1Control(
            sample(2, load), actions,
            { writes.add((testScheduler.currentTime - origin) to it.toHexString()) },
            { sample(if (writes.lastOrNull()?.second == start) 4 else 2, load) },
            {},
        )
        return writes
    }
}
