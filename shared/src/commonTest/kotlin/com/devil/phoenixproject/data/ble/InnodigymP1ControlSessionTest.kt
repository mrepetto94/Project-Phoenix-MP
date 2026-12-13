package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InnodigymP1ControlSessionTest {
    @Test
    fun queuedStopCancelsStartBeforeTheWrite() = runTest {
        val writes = mutableListOf<String>()
        runInnodigymP1Control(
            sample(),
            actions(InnodigymP1Action.StartAt(100), InnodigymP1Action.Stop),
            { writes.add(it.toHexString()) },
            { sample() },
            {},
        )
        assertFalse(InnodigymP1Control.start().toHexString() in writes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deadlineInterruptsAnUnresponsivePollAndSendsStop() = runTest {
        val commands = Channel<InnodigymP1Action>(1)
        commands.send(InnodigymP1Action.StartAt(100))
        val writes = mutableListOf<Pair<Long, String>>()
        var confirmed = false
        runInnodigymP1Control(
            sample(),
            commands,
            {
                writes.add(testScheduler.currentTime to it.toHexString())
                if (it.contentEquals(InnodigymP1Control.stop())) commands.close()
            },
            {
                when {
                    writes.size != 1 -> sample()
                    confirmed -> awaitCancellation()
                    else -> {
                        confirmed = true
                        sample(actual = 100)
                    }
                }
            },
            {},
        )
        assertEquals(listOf(0L to "f50800050499c2fa", 10_000L to "f508000502eee2fa"), writes)
    }

    @Test
    fun mismatchedModeBytesDoNotArmStart() {
        val telemetry = sample().copy(secondModeRaw = InnodigymP1Mode.Chain.code)
        assertFalse(InnodigymP1ControlState(telemetry, false).canStart)
    }

    @Test
    fun startAtRequiresTheSameExpectedLoadOnAFreshRead() = runTest {
        val writes = mutableListOf<String>()
        val commands = Channel<InnodigymP1Action>(1)
        commands.send(InnodigymP1Action.StartAt(100))
        runInnodigymP1Control(
            sample(),
            commands,
            { writes.add(it.toHexString()) },
            { sample(load = 20) },
            { if (it.telemetry.loadFieldsRaw[0] == 20) commands.close() },
        )
        assertTrue(writes.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stopInterruptsWaitingForStartConfirmation() = runTest {
        val commands = Channel<InnodigymP1Action>(Channel.UNLIMITED)
        commands.send(InnodigymP1Action.StartAt(20))
        val writes = mutableListOf<String>()
        launch {
            delay(100)
            commands.send(InnodigymP1Action.Stop)
            commands.close()
        }
        runInnodigymP1Control(
            sample(load = 20),
            commands,
            { writes.add(it.toHexString()) },
            {
                if (writes.size == 1) awaitCancellation()
                sample(load = 20)
            },
            {},
        )
        assertEquals(listOf("f50800050499c2fa", "f508000502eee2fa"), writes)
        assertEquals(100L, testScheduler.currentTime)
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun nextWriteWaitsForTheCapturedCommandInterval() = runTest {
        val writesAt = mutableListOf<Long>()
        val send = InnodigymP1PacedWriter(testScheduler.timeSource) { writesAt.add(testScheduler.currentTime) }
        send(InnodigymP1Control.configure(InnodigymP1Mode.Eccentric, 100))
        send(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST)
        assertEquals(listOf(0L, 300L), writesAt)
    }

    @Test
    fun activePhaseWithIdleLoadsStillDisablesStartAndConfiguration() = runTest {
        val active = sample(phase = 4)
        val writes = mutableListOf<String>()
        runInnodigymP1Control(
            active,
            actions(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 60), InnodigymP1Action.Start),
            { writes.add(it.toHexString()) },
            { active },
            { assertFalse(it.canConfigure) },
        )
        assertTrue(writes.isEmpty())
    }

    @Test
    fun connectAndCloseDoNotStartOrWrite() = runTest {
        val commands = Channel<InnodigymP1Action>(Channel.UNLIMITED)
        commands.close()
        val writes = mutableListOf<String>()
        runInnodigymP1Control(sample(), commands, { writes.add(it.toHexString()) }, { sample() }, {})
        assertTrue(writes.isEmpty())
    }

    @Test
    fun stopReturnsToIdleAndDoesNotRearm() = runTest {
        val commands = actions(InnodigymP1Action.Start, InnodigymP1Action.Stop)
        val writes = mutableListOf<String>()
        val readings = listOf(sample(actual = 100), sample()).iterator()
        val states = mutableListOf<InnodigymP1ControlState>()
        runInnodigymP1Control(sample(), commands, { writes.add(it.toHexString()) }, { readings.next() }, { states.add(it) })
        assertEquals(listOf(InnodigymP1Control.start().toHexString(), InnodigymP1Control.stop().toHexString()), writes)
        assertFalse(states.last().mayBeRunning)
    }

    @Test
    fun attemptsPhysicalReleaseCommandWhenTelemetryFailsAfterStart() = runTest {
        val writes = mutableListOf<String>()
        assertFailsWith<IllegalStateException> {
            runInnodigymP1Control(
                sample(),
                actions(InnodigymP1Action.Start),
                { writes.add(it.toHexString()) },
                { error("lost telemetry") },
                {},
            )
        }
        assertEquals(listOf(InnodigymP1Control.start().toHexString(), InnodigymP1Control.stop().toHexString()), writes)
    }

    @Test
    fun configurationIsConfirmedAndStartIsIgnoredOutsideStandard() = runTest {
        val mode = InnodigymP1Mode.Chain
        val writes = mutableListOf<String>()
        val states = mutableListOf<InnodigymP1ControlState>()
        runInnodigymP1Control(
            sample(),
            actions(InnodigymP1Action.Configure(mode, 150), InnodigymP1Action.Start),
            { writes.add(it.toHexString()) },
            { sample(mode, load = 150) },
            { states.add(it) },
        )
        assertEquals(listOf(InnodigymP1Control.configure(mode, 150).toHexString()), writes)
        assertEquals(mode.code, states.last().telemetry.modeRaw)
        assertFalse(states.last().canStart)
    }

    private fun sample(
        mode: InnodigymP1Mode = InnodigymP1Mode.Standard,
        load: Int = 100,
        actual: Int = 49,
        phase: Int = if (actual == 49) 2 else 4,
    ) = InnodigymP1Parser.WorkoutTelemetry(mode.code, listOf(load, load, actual, actual), listOf(0, 0), phase, phase)

    private fun actions(vararg action: InnodigymP1Action) =
        Channel<InnodigymP1Action>(Channel.UNLIMITED).apply {
            action.forEach { check(trySend(it).isSuccess) }
            close()
        }
}
