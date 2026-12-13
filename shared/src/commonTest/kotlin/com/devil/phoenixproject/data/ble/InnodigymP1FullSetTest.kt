package com.devil.phoenixproject.data.ble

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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class InnodigymP1FullSetTest {
    private val trial = InnodigymP1Action.StartAt(20)
    private val stop = InnodigymP1Action.Stop
    private fun start(load: Int = 20) = InnodigymP1Action.StartSet(load, physicalStopVerified = true)

    /** Fake control boundary. As in production, the Stop write completes only after the ACK. */
    private class Rig(private val scope: TestScope, var load: Int = 20) {
        val commands = Channel<InnodigymP1Action>(Channel.UNLIMITED)
        var active = false
        var failure: Exception? = null
        val starts = mutableListOf<Long>()
        val stops = mutableListOf<Long>()
        val configurations = mutableListOf<Int>()
        val states = mutableListOf<InnodigymP1ControlState>()
        val latest get() = states.last()
        var onLinkFailure: () -> Unit = {}
        var beforeWrite: suspend (start: Boolean) -> Unit = {}
        var read: suspend () -> InnodigymP1Parser.WorkoutTelemetry = { sample() }

        fun sample(phase: Int = if (active) 4 else 2) = InnodigymP1Parser.WorkoutTelemetry(
            InnodigymP1Mode.Standard.code, listOf(load, load, 49, 49), listOf(9, 9), phase, phase,
        )

        private suspend fun write(bytes: ByteArray) {
            when {
                bytes.contentEquals(InnodigymP1Control.start()) -> {
                    beforeWrite(true)
                    starts.add(scope.testScheduler.currentTime)
                    active = true
                }
                bytes.contentEquals(InnodigymP1Control.stop()) -> {
                    stops.add(scope.testScheduler.currentTime)
                    beforeWrite(false)
                    active = false
                }
                bytes.contentEquals(InnodigymP1Control.configure(InnodigymP1Mode.Standard, 20)) -> {
                    configurations.add(20)
                    load = 20
                }
                bytes.contentEquals(InnodigymP1Control.configure(InnodigymP1Mode.Standard, 30)) -> {
                    configurations.add(30)
                    load = 30
                }
                bytes.contentEquals(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST) -> Unit
                else -> error("Unexpected command")
            }
        }

        // Keep the existing local tests instantaneous. Wrist writes always
        // cross the real pacing and revocation boundary, with a fake radio.
        val guarded = InnodigymP1ControlTransport(::write, Channel(Channel.UNLIMITED), scope.testScheduler.timeSource)

        val job = scope.launch {
            try {
                runInnodigymP1Control(
                    sample(), commands,
                    ::write,
                    { read() },
                    { states.add(it) },
                    { onLinkFailure() },
                    sendIfCurrent = guarded::sendIfCurrent,
                )
            } catch (e: IllegalStateException) {
                failure = e
            }
        }

        fun send(command: InnodigymP1Action) {
            check(commands.trySend(command).isSuccess)
            scope.runCurrent()
        }

        fun arm() {
            send(InnodigymP1Action.StartAt(20))
            assertTrue(latest.runningConfirmed)
            assertFalse(latest.canStartSet)
            send(InnodigymP1Action.Stop)
            assertTrue(latest.canStartSet)
            assertFalse(latest.stopping)
        }

        suspend fun finish() {
            commands.close()
            job.join()
            assertEquals(null, failure)
        }
    }

    @Test fun fullSetRequiresLowLoadManualStopOnThisConnectionAndPhysicalStopConfirmation() = runTest {
        val rig = Rig(this)
        rig.send(start())
        assertTrue(rig.starts.isEmpty())
        rig.arm()
        rig.send(InnodigymP1Action.StartSet(20, physicalStopVerified = false))
        assertEquals(1, rig.starts.size)
        rig.finish()

        val reconnected = Rig(this)
        reconnected.send(start())
        assertFalse(reconnected.latest.setArmed)
        assertTrue(reconnected.starts.isEmpty())
        reconnected.finish()
    }

    private fun checkLoad(previous: Int, valid: () -> Boolean = { true }) =
        InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 20, valid, previous, checkOnly = true)

    @Test fun guardedCheckReductionDoesNotStartOrArmAndTheTrialRequiresAnActiveStop() = runTest {
        val rig = Rig(this, load = 80)
        rig.send(checkLoad(80))
        assertEquals(listOf(20), rig.configurations)
        assertTrue(rig.starts.isEmpty())
        assertFalse(rig.latest.setArmed)
        rig.send(start())
        assertTrue(rig.starts.isEmpty())
        rig.send(InnodigymP1Action.StartAt(20) { true })
        advanceTimeBy(301)
        assertTrue(rig.latest.runningConfirmed)
        assertFalse(rig.latest.setArmed)
        rig.send(stop)
        assertTrue(rig.latest.canStartSet)
        assertEquals(1, rig.stops.size)
        rig.load = 80
        advanceTimeBy(301)
        rig.send(checkLoad(80))
        assertEquals(listOf(20), rig.configurations)
        rig.finish()
    }

    @Test fun onlyAnUnarmedExplicitWholeStandardReductionCanUseTheCheckPath() = runTest {
        for (load in listOf(20, 25, 30, 75, 80, 100, 110)) {
            val rig = Rig(this, load = load)
            val request = checkLoad(load)
            rig.send(request.copy(valid = null, previousDeciKg = null))
            rig.send(request.copy(valid = null))
            rig.send(request.copy(previousDeciKg = null))
            rig.send(request.copy(previousDeciKg = load + 10))
            rig.send(request.copy(mode = InnodigymP1Mode.Eccentric))
            rig.send(request.copy(rawLoad = 30))
            rig.send(request.copy(checkOnly = false))
            rig.send(checkLoad(load) { false })
            assertTrue(rig.configurations.isEmpty())
            rig.send(request)
            assertEquals(if (load in setOf(30, 80, 100)) listOf(20) else emptyList(), rig.configurations)
            assertFalse(rig.latest.setArmed)
            assertTrue(rig.starts.isEmpty())
            rig.finish()
        }
    }

    @Test fun guardedTrialCannotStartAtHigherLoadOrWithAnExtendedDeadline() = runTest {
        for (load in listOf(20, 80)) {
            val rig = Rig(this, load = load)
            rig.send(InnodigymP1Action.StartAt(load, extended = load == 20) { true })
            rig.send(InnodigymP1Action.StartAt(load) { false })
            assertTrue(rig.starts.isEmpty())
            assertFalse(rig.latest.setArmed)
            rig.finish()
        }
    }

    @Test fun guardedCheckAndTrialRejectChangedReadbackOrRevocationIncludingDuringPacing() = runTest {
        for (trial in listOf(true, false)) {
            for (fault in 0..4) {
                val rig = Rig(this, load = if (trial) 20 else 80)
                var valid = true
                val request = if (trial) InnodigymP1Action.StartAt(20) { valid } else checkLoad(80) { valid }
                rig.guarded.send(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST)
                rig.read = {
                    when (fault) {
                        0 -> rig.sample().copy(loadFieldsRaw = listOf(rig.load, 30, 49, 49))
                        1 -> rig.sample().copy(loadFieldsRaw = listOf(30, 30, 49, 49))
                        2 -> rig.sample().copy(secondModeRaw = InnodigymP1Mode.Speed.code)
                        3 -> rig.sample().also { valid = false }
                        else -> rig.sample()
                    }
                }
                rig.send(request)
                if (fault == 4) {
                    advanceTimeBy(299)
                    valid = false
                    advanceTimeBy(2)
                }
                assertTrue(rig.starts.isEmpty())
                assertTrue(rig.configurations.isEmpty())
                assertFalse(rig.latest.setArmed)
                assertEquals(request, rig.latest.processed)
                rig.finish()
            }
        }
    }

    @Test fun stopPreemptsGuardedTrialAndCheckDuringReadOrPacingWithoutArming() = runTest {
        for (trial in listOf(true, false)) {
            for (inRead in listOf(true, false)) {
                val rig = Rig(this, load = if (trial) 20 else 80)
                rig.guarded.send(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST)
                var stalled = inRead
                rig.read = {
                    if (stalled) {
                        stalled = false
                        awaitCancellation()
                    }
                    rig.sample()
                }
                val request = if (trial) InnodigymP1Action.StartAt(20) { true } else checkLoad(80)
                // All four cases share the same virtual clock. Rig records absolute write times.
                val requestAt = testScheduler.currentTime
                rig.send(request)
                advanceTimeBy(50)
                rig.send(stop)
                assertTrue(rig.starts.isEmpty())
                assertTrue(rig.configurations.isEmpty())
                assertEquals(listOf(requestAt + 50L), rig.stops)
                assertEquals(if (trial) stop else request, rig.latest.processed)
                assertFalse(rig.latest.setArmed)
                rig.finish()
            }
        }
    }

    @Test fun wristStopReportsTerminalStopAfterReleaseAndAllowsAnotherSet() = runTest {
        val rig = Rig(this)
        val wrist = InnodigymP1Action.StartSet(20, true) { true }
        rig.arm()
        repeat(2) {
            rig.send(wrist)
            advanceTimeBy(301)
            assertTrue(rig.latest.runningConfirmed)
            rig.send(stop)
            assertTrue(rig.latest.canStartSet)
            assertEquals(stop, rig.latest.processed)
        }
        rig.finish()
    }

    @Test fun wristStopDuringFreshReadDoesNotAuthorizeAStartOrLeaveStopPending() = runTest {
        val rig = Rig(this)
        rig.arm()
        var first = true
        rig.read = {
            if (first) {
                first = false
                awaitCancellation()
            }
            rig.sample()
        }
        rig.send(InnodigymP1Action.StartSet(20, true) { true })
        rig.send(stop)
        assertEquals(1, rig.starts.size)
        assertTrue(rig.latest.canConfigure)
        assertEquals(stop, rig.latest.processed)
        rig.finish()
    }

    @Test fun wristRevokedDuringFreshReadNeverStarts() = runTest {
        val rig = Rig(this)
        rig.arm()
        var valid = true
        rig.read = {
            valid = false
            rig.sample()
        }
        val wrist = InnodigymP1Action.StartSet(20, true) { valid }
        rig.send(wrist)
        assertEquals(1, rig.starts.size)
        assertEquals(wrist, rig.latest.processed)
        rig.finish()
    }

    @Test fun wristRevocationDuringPacingPreventsBothStartAndLoadChange() = runTest {
        for (start in listOf(true, false)) {
            val rig = Rig(this)
            rig.arm()
            rig.guarded.send(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST)
            var valid = true
            val action = if (start) InnodigymP1Action.StartSet(20, true) { valid }
                else InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 30, { valid }, previousDeciKg = 20)
            rig.send(action)
            advanceTimeBy(299)
            valid = false
            advanceTimeBy(2)
            assertEquals(1, rig.starts.size)
            assertEquals(1, rig.stops.size)
            assertTrue(rig.configurations.isEmpty())
            assertEquals(action, rig.latest.processed)
            assertTrue(rig.latest.canStartSet)
            rig.finish()
        }
    }

    @Test fun wristConfigureRequiresPreviousLoadAndRespectsManualChangesOnEitherCable() = runTest {
        for (loads in listOf(20 to 30, 30 to 20, 40 to 40, 20 to 20)) {
            val rig = Rig(this)
            rig.arm()
            rig.send(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 30, { true }))
            assertTrue(rig.configurations.isEmpty())
            var reads = 0
            rig.read = {
                if (reads++ == 0) rig.sample().copy(loadFieldsRaw = listOf(loads.first, loads.second, 49, 49))
                else rig.sample()
            }
            rig.send(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 30, { true }, previousDeciKg = 20))
            assertEquals(if (loads == 20 to 20) listOf(30) else emptyList(), rig.configurations)
            rig.finish()
        }
    }

    @Test fun neitherExpiryNorIdleStopNorManualStopAtHigherLoadArmsASet() = runTest {
        val rig = Rig(this)
        rig.send(trial)
        advanceTimeBy(10_000)
        runCurrent()
        assertFalse(rig.latest.setArmed)
        rig.send(stop)
        assertFalse(rig.latest.setArmed)
        rig.load = 80
        advanceTimeBy(301)
        rig.send(InnodigymP1Action.StartAt(80))
        assertTrue(rig.latest.runningConfirmed)
        rig.send(stop)
        assertFalse(rig.latest.setArmed)
        rig.send(start(80))
        assertEquals(2, rig.starts.size)
        rig.finish()
    }

    @Test fun manualStopBeforeActiveConfirmationCannotArmASet() = runTest {
        val rig = Rig(this)
        rig.read = { if (rig.active) awaitCancellation() else rig.sample() }
        rig.send(trial)
        assertTrue(rig.latest.mayBeRunning)
        assertFalse(rig.latest.runningConfirmed)
        rig.send(stop)
        assertFalse(rig.latest.setArmed)
        rig.finish()
    }

    @Test fun fullSetRequiresSymmetricFreshLoadAndRejectsAnUnsupportedLoad() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.read = { rig.sample().copy(loadFieldsRaw = listOf(20, 30, 49, 49)) }
        rig.send(start())
        assertFalse(rig.latest.canStartSet)
        rig.read = { rig.sample() }
        rig.load = 200
        advanceTimeBy(301)
        assertFalse(rig.latest.canStartSet)
        rig.send(start(200))
        assertEquals(1, rig.starts.size)
        rig.finish()
    }

    @Test fun fullSetsCanEndAfter146SecondsOrOnTheirOwnDeadlineWithoutRestarting() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.load = 80
        advanceTimeBy(301)
        rig.send(start(80))
        advanceTimeBy(146_000)
        assertTrue(rig.latest.runningConfirmed)
        rig.send(stop)
        assertTrue(rig.latest.canStartSet)
        advanceTimeBy(60_000)
        assertEquals(2, rig.starts.size)
        rig.send(start(80))
        advanceTimeBy(179_999)
        assertTrue(rig.latest.runningConfirmed)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(rig.latest.canStartSet)
        assertEquals(listOf(0L, 146_000L, 180_000L), rig.stops.zip(rig.starts) { end, begin -> end - begin })
        rig.finish()
    }

    @Test fun stopPreemptsAFullSetWaitingForThePacedStartWrite() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.beforeWrite = { if (it) delay(300) }
        rig.send(start())
        advanceTimeBy(50)
        rig.send(stop)
        assertEquals(1, rig.starts.size)
        assertEquals(50L, rig.stops.last())
        assertTrue(rig.latest.canConfigure)
        rig.finish()
    }

    @Test fun explicitStopPreemptsFullSetPollAndDiscardsStartsDuringStop() = runTest {
        val rig = Rig(this)
        rig.arm()
        var activePolls = 0
        rig.read = { if (rig.active && ++activePolls > 1) awaitCancellation() else rig.sample() }
        rig.beforeWrite = { if (!it) delay(100) }
        rig.send(start())
        advanceTimeBy(400)
        rig.send(stop)
        assertTrue(rig.latest.stopping)
        assertTrue(rig.latest.mayBeRunning)
        assertFalse(rig.latest.canConfigure)
        rig.send(start())
        advanceTimeBy(500)
        assertEquals(400L, rig.stops.last())
        assertTrue(rig.latest.canConfigure)
        assertEquals(2, rig.starts.size)
        rig.finish()
    }

    @Test fun expiredRetainedPollWarnsAndRequestsReleaseInsteadOfPublishingIdle() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.send(start())
        assertTrue(rig.latest.runningConfirmed)
        var elapsed = 0L
        val failures = mutableListOf<Int>()
        rig.onLinkFailure = { failures.add(rig.stops.size) }
        rig.read = guardedP1Telemetry(
            read = {
                elapsed += 1_301L
                rig.sample(phase = 2)
            },
            required = { true },
            elapsed = { elapsed },
        )
        rig.job.join()
        assertEquals("P1 Max lost continuous telemetry", rig.failure?.message)
        assertEquals(listOf(1), failures)
        assertEquals(2, rig.stops.size)
        assertTrue(rig.latest.mayBeRunning)
        assertFalse(rig.latest.canConfigure)
    }

    @Test fun missingFullSetTelemetryTriggersReleaseLongBeforeDeadlineAndNeverPublishesIdle() = runTest {
        val rig = Rig(this)
        rig.arm()
        var activePolls = 0
        rig.read = { if (rig.active && ++activePolls > 1) awaitCancellation() else rig.sample() }
        rig.send(start())
        rig.job.join()
        assertTrue(rig.failure != null)
        assertEquals(2_800L, rig.stops.last())
        assertTrue(rig.latest.mayBeRunning)
        assertFalse(rig.latest.canConfigure)
    }

    @Test fun channelOrModeDriftAbortsAndDoesNotAuthorizeAnotherSet() = runTest {
        for (fault in 0..2) {
            val rig = Rig(this)
            rig.arm()
            rig.send(start())
            rig.read = {
                when (fault) {
                    0 -> rig.sample().copy(phaseTwoRaw = 2)
                    1 -> rig.sample().copy(secondModeRaw = InnodigymP1Mode.Speed.code)
                    else -> rig.sample().copy(loadFieldsRaw = listOf(20, 30, 49, 49))
                }
            }
            rig.job.join()
            assertTrue(rig.failure != null)
            assertEquals(2, rig.stops.size)
            assertFalse(rig.latest.canStartSet)
        }
    }

    @Test fun stopWithAChangedLoadCannotArmASet() = runTest {
        val rig = Rig(this)
        rig.send(trial)
        rig.beforeWrite = { if (!it) rig.load = 80 }
        rig.send(stop)
        rig.job.join()
        assertTrue(rig.failure != null)
        assertFalse(rig.latest.setArmed)
        assertFalse(rig.latest.canStartSet)
    }

    @Test fun stopAckLossCannotArmASetOrPublishIdle() = runTest {
        val rig = Rig(this)
        rig.send(trial)
        rig.beforeWrite = { if (!it) error("No Stop acknowledgement") }
        rig.send(stop)
        rig.job.join()
        assertTrue(rig.failure != null)
        assertFalse(rig.latest.setArmed)
        assertTrue(rig.latest.mayBeRunning)
        assertFalse(rig.latest.canConfigure)
    }

    @Test fun stopAcknowledgementWithoutIdleIsNeverASuccess() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.send(start())
        rig.read = { rig.sample(phase = 4) }
        rig.send(stop)
        rig.job.join()
        assertTrue(rig.failure != null)
        assertTrue(rig.latest.mayBeRunning)
        assertTrue(rig.latest.stopping)
        assertFalse(rig.latest.canStartSet)
    }

    @Test fun earlyFailureCallbackCannotBlockStopOrMaskTheLinkFailure() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.send(start())
        val reports = mutableListOf<Int>()
        rig.onLinkFailure = {
            reports.add(rig.stops.size)
            error("UI failure")
        }
        rig.read = { error("Radio failed") }
        rig.beforeWrite = { if (!it) awaitCancellation() }
        rig.job.join()
        assertEquals(listOf(1), reports)
        assertEquals(2, rig.stops.size)
        assertEquals("Radio failed", rig.failure?.message)
        assertEquals("UI failure", rig.failure?.suppressedExceptions?.single()?.message)
        assertTrue(rig.latest.mayBeRunning)
        assertEquals(1_050L, testScheduler.currentTime)
    }

    @Test fun cancellationWhileRunningRequestsReleaseWithoutRestartOrFalseConfirmation() = runTest {
        val rig = Rig(this)
        rig.arm()
        rig.send(start())
        var failures = 0
        rig.onLinkFailure = { failures++ }
        advanceTimeBy(30_000)
        rig.job.cancelAndJoin()
        assertEquals(0, failures)
        assertEquals(2, rig.starts.size)
        assertEquals(30_000L, rig.stops.last())
        assertTrue(rig.latest.mayBeRunning)
    }
}
