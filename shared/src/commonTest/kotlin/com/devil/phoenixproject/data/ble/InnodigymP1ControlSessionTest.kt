package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InnodigymP1ControlSessionTest {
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
    ) = InnodigymP1Parser.WorkoutTelemetry(mode.code, listOf(load, load, actual, actual), listOf(0, 0))

    private fun actions(vararg action: InnodigymP1Action) =
        Channel<InnodigymP1Action>(Channel.UNLIMITED).apply {
            action.forEach { check(trySend(it).isSuccess) }
            close()
        }
}
