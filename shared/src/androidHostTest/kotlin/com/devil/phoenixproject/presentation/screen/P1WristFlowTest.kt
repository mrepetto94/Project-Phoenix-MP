package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1Control
import com.devil.phoenixproject.data.ble.InnodigymP1ControlTransport
import com.devil.phoenixproject.data.ble.InnodigymP1DiagnosticResult
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Observer
import com.devil.phoenixproject.data.ble.InnodigymP1Parser
import com.devil.phoenixproject.data.ble.runInnodigymP1Control
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class P1WristFlowTest {
    // Only the peripheral and storage boundary are fakes. The transport still
    // paces the writes, decodes notifications and waits for a real Stop ACK frame.
    private class Radio {
        val notifications = Channel<ByteArray>(Channel.UNLIMITED)
        val writes = mutableListOf<String>()
        var counter = 0
        var connected = true
        var stopAttempts = 0
        private var moving = false
        private var deciKg = 20

        fun setAtPanel(kg: Int) {
            check(connected && !moving)
            deciKg = 10 * kg
        }

        private fun telemetry(): ByteArray {
            // Protocol v6, two identical cable measurements. The device counters
            // are cumulative across sets, not reset on Start or Stop.
            val body = ByteArray(34)
            body[0] = 0x09
            body[1] = 0x04
            for (side in 0..1) {
                body[2 + side] = if (moving) 4 else 2
                body[4 + side] = InnodigymP1Mode.Standard.code.toByte()
                body[9 + 2 * side] = deciKg.toByte()
                body[13 + 2 * side] = 49
                body[17 + 2 * side] = counter.toByte()
            }
            return InnodigymP1Parser.encodeRequest(body)
        }

        suspend fun write(bytes: ByteArray) {
            if (bytes.contentEquals(InnodigymP1Control.stop())) stopAttempts++
            check(connected) { "simulated disconnect" }
            when {
                bytes.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST) -> notifications.send(telemetry())
                bytes.contentEquals(InnodigymP1Control.configure(InnodigymP1Mode.Standard, 20)) -> {
                    check(!moving)
                    writes += "load 2"
                    deciKg = 20
                }
                bytes.contentEquals(InnodigymP1Control.configure(InnodigymP1Mode.Standard, 60)) -> {
                    check(!moving)
                    writes += "load 6"
                    deciKg = 60
                }
                bytes.contentEquals(InnodigymP1Control.configure(InnodigymP1Mode.Standard, 80)) -> {
                    check(!moving)
                    writes += "load 8"
                    deciKg = 80
                }
                bytes.contentEquals(InnodigymP1Control.start()) -> {
                    check(!moving)
                    writes += "start ${deciKg / 10}"
                    moving = true
                }
                bytes.contentEquals(InnodigymP1Control.stop()) -> {
                    writes += "stop"
                    moving = false
                    notifications.send("f50a00d00502008f69fa".hexToByteArray())
                }
                else -> error("Unexpected radio write")
            }
        }
    }

    private class Flow(
        private val scope: TestScope,
        plan: P1Day = P1Day("2026-12-13", "pull", "Pull", List(2) { P1Prescription("Row", 10, 8, 30) }),
        private val phoneOnly: Boolean = false,
    ) {
        private val labels = P1WristLabels("Free", "kg/cavo", "Enable", "Check", "Stop on machine")
        private val tracker = InnodigymP1Observer()
        private val clock = scope.testScheduler
        private fun now() = 1_000_000L + clock.currentTime
        val day = P1DailyState(P1Turn(plan.date, "Free", 60, plan = plan), P1Turn(plan.date, "Guest", 60))
        val wrist = P1Wrist(day, clock.timeSource, ::now)
        val radio = Radio()
        private val transport = InnodigymP1ControlTransport(radio::write, radio.notifications, clock.timeSource)
        private var id = 0
        fun watch(online: Boolean) {
            wrist.status = mapOf("paired" to "1", "installed" to "1", "reachable" to if (online) "1" else "0")
        }
        private val actions = run {
            // User opts in on an already idle phone screen. A fresh control
            // connection still has to prove its own release path.
            day.linked = true
            day.idle = true
            if (!phoneOnly) watch(true)
            wrist.enable(onPhone = phoneOnly)
            day.disconnected()
            wrist.begin()
        }
        private val job = scope.launch {
            try {
                runInnodigymP1Control(
                    transport.readTelemetry(), actions, transport::send, transport::readTelemetry,
                    onState = { state ->
                        if (wrist.observe(state)) {
                            tracker.sample(state.telemetry, clock.currentTime)
                            assertNull(day.reading(tracker, now()))
                        }
                    },
                    onLinkFailure = {
                        wrist.close()
                        day.disconnected()
                        day.failure = InnodigymP1DiagnosticResult.ReadFailed
                    },
                    sendIfCurrent = transport::sendIfCurrent,
                )
            } catch (failure: IllegalStateException) {
                if (radio.connected || failure.message != "simulated disconnect") throw failure
            }
        }

        fun advance(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        fun state() = wrist.snapshot(labels)

        fun tap(action: String, vararg fields: Pair<String, String>,
                live: Boolean = action == "prepare" || action == "confirm"): Boolean {
            val source = if (live) mapOf("origin" to "live") else mapOf("origin" to "native", "heartbeat" to "pulse")
            val message = source + mapOf("action" to action, "id" to "gesture-${++id}", "token" to state().getValue("token"))
            val budget = if (!live && action in setOf("checkStart", "checkLoad", "start", "load"))
                mapOf("budgetMs" to "1400") else emptyMap()
            val accepted = wrist.receive(message + budget + fields) { rir ->
                val draft = assertNotNull(day.draft(rir, "Free"))
                day.owner.append(assertNotNull(draft.observed))
                day.pending = null
                day.review = null
            }
            scope.runCurrent()
            return accepted
        }

        fun phoneTrial() {
            advance(600)
            assertTrue(wrist.preflight)
            assertTrue(radio.writes.isEmpty())
            assertTrue(wrist.phoneCheckStart(wrist.checkRevision))
            advance(1_500)
            assertTrue(wrist.machine?.runningConfirmed == true)
            assertTrue(wrist.stop())
            advance(1_500)
            assertTrue(wrist.armed)
            if (phoneOnly) assertEquals(2, day.load?.kg) else assertEquals("2", state()["kg"])
            assertTrue(day.owner.log.sets.isEmpty())
        }

        fun preparePhone() {
            phoneTrial()
            assertEquals("0", state()["canStart"])
            assertTrue(tap("load", "kg" to "8"))
            advance(1_500)
            assertEquals("8", state()["kg"])
            assertEquals("1", state()["canStart"])
            assertEquals(listOf("start 2", "stop", "load 8"), radio.writes)
        }

        fun startSet(kg: Int = 8) {
            val before = radio.writes.toList()
            assertEquals(kg.toString(), state()["kg"])
            assertEquals("1", state()["canStart"])
            val revision = state().getValue("token")
            assertTrue(tap("prepare", "kg" to kg.toString()))
            advance(1_200)
            assertEquals(before, radio.writes)
            assertEquals("1", state()["canConfirm"])
            assertTrue(revision != state()["token"])
            assertTrue(tap("confirm", "kg" to kg.toString()))
            advance(1_500)
            assertEquals(before + "start $kg", radio.writes)
            assertEquals("active", state()["phase"])
            assertTrue(wrist.machine?.runningConfirmed == true)
        }

        fun tenRepsAndStop(rir: String, liveOnly: Boolean = false) {
            for (rep in 1..10) {
                radio.counter++
                advance(1_200)
                assertEquals(rep.toString(), state()["reps"])
            }
            assertEquals("1", state()["canStop"])
            assertTrue(tap("stop", live = liveOnly))
            advance(1_500)
            assertEquals("review", state()["phase"])
            assertEquals("0", state()["canSave"])
            if (!liveOnly) assertFalse(tap("save", "reps" to "10", "rir" to rir))
            val end = assertNotNull(day.review).end
            val rest = assertNotNull(day.owner.next).rest
            advance(6_000)
            assertEquals("1", state()["canSave"])
            assertEquals("10", state()["reps"])
            assertTrue(tap("save", "reps" to state().getValue("reps"), "rir" to rir, live = liveOnly))
            assertEquals(end + rest * 1000L, day.owner.until)
        }

        suspend fun finish() {
            actions.close()
            job.join()
        }
    }

    @Test fun phoneTrainsWithoutAWristAndNeitherConfigurationNorRestCanStartASet() = runTest {
        val f = Flow(this, phoneOnly = true)
        f.phoneTrial()
        assertTrue(f.wrist.status.isEmpty())
        val check = assertNotNull(f.wrist.phoneGrant())
        assertFalse(f.wrist.phoneStart(check)) // The plan requires 8, not the 2 kg verification.
        assertTrue(f.wrist.phoneLoad(check, 8))
        f.advance(1_500)
        assertEquals(listOf("start 2", "stop", "load 8"), f.radio.writes)
        for (index in 0..1) {
            val current = assertNotNull(f.wrist.phoneGrant())
            assertTrue(f.wrist.phoneStart(current))
            f.advance(1_500)
            assertTrue(f.wrist.stopAvailable)
            repeat(10) { f.radio.counter++; f.advance(1_200) }
            assertTrue(f.wrist.stop())
            f.advance(7_500)
            val result = assertNotNull(f.day.draft("2", "Free")?.observed)
            assertEquals(10, result.reps)
            assertEquals(8, result.kg)
            f.day.owner.append(result)
            f.day.pending = null
            f.day.review = null
            assertNull(f.wrist.phoneGrant())
            if (index == 0) f.advance(30_000)
            assertFalse(f.wrist.phoneStart(current))
        }
        assertTrue(f.day.owner.log.complete)
        assertEquals(listOf("start 2", "stop", "load 8", "start 8", "stop", "start 8", "stop"), f.radio.writes)
        f.finish()
    }

    @Test fun onlyADeliberateLiveWatchStopAndConfirmedReleaseUnlockTheSquat() = runTest {
        val plan = P1Day("2026-12-13", "squat", "Squat", listOf(180, 0).map {
            P1Prescription("Belt squat", 10, null, it, rir = "2")
        })
        val f = Flow(this, plan)
        f.radio.setAtPanel(8)
        f.advance(900)
        assertTrue(f.radio.writes.isEmpty())
        assertEquals("8", f.state()["kg"])
        assertEquals("1", f.state()["canCheckLoad"])
        assertFalse(f.tap("checkStart"))
        assertFalse(f.tap("checkLoad", live = true))
        assertTrue(f.tap("checkLoad"))
        f.advance(1500)
        assertEquals(listOf("load 2"), f.radio.writes)
        assertEquals("2", f.state()["kg"])
        assertEquals("1", f.state()["canCheckStart"])
        assertTrue(f.tap("checkStart"))
        assertFalse(f.tap("checkStart"))
        f.advance(1500)
        assertEquals("1", f.state()["checkRunning"])
        assertFalse(f.tap("start", "kg" to "2"))
        // Only the authenticated phone bridge may stamp this after a fresh Stop.
        assertTrue(f.tap("stop", "verifiedPress" to "1"))
        assertFalse(f.wrist.armed)
        f.advance(1500)
        assertTrue(f.wrist.armed)
        assertTrue(f.day.owner.log.sets.isEmpty())
        assertTrue(f.wrist.pauseForWatch())
        for (kg in listOf(6, 8)) {
            assertTrue(f.tap("load", "kg" to kg.toString()))
            f.advance(1500)
            assertTrue(f.tap("start", "kg" to kg.toString()))
            f.advance(1500)
            f.tenRepsAndStop("2")
            if (kg == 6) f.advance(180_000)
        }
        assertEquals("done", f.state()["phase"])
        assertEquals(listOf(10, 10), f.day.owner.log.sets.map { it.reps })
        assertEquals(listOf("load 2", "start 2", "stop", "load 6", "start 6", "stop",
            "load 8", "start 8", "stop"), f.radio.writes)
        f.finish()
    }

    @Test fun staleAndInterruptedWatchChecksNeverArmOrRestart() = runTest {
        val f = Flow(this)
        f.advance(600)
        assertTrue(f.tap("checkStart"))
        f.watch(false)
        f.watch(true)
        f.advance(1500)
        assertTrue(f.radio.writes.isEmpty())
        assertFalse(f.wrist.probe.physicalReady)
        assertTrue(f.tap("checkStart"))
        f.advance(12_000)
        assertFalse(f.wrist.armed)
        assertFalse(f.wrist.probe.physicalReady)
        assertTrue(f.wrist.probe.checkFailed)
        assertEquals(listOf("start 2", "stop"), f.radio.writes)
        f.advance(5000)
        assertEquals(listOf("start 2", "stop"), f.radio.writes)
        f.finish()
    }

    @Test fun lockedPhoneProjectsNextPrescriptionWithoutWaitingForAUiFrame() = runTest {
        val f = Flow(this, P1Day("2026-12-13", "lower", "Lower", listOf(
            P1Prescription("Belt squat", 10, 8, 180, rir = "2"),
            P1Prescription("Row", 12, 6, 0, rir = "3"),
        )))
        f.preparePhone()
        assertTrue(f.wrist.pauseForWatch())
        assertEquals("Belt squat", f.state()["exercise"])
        assertEquals("1/2 · 8 kg/cavo · × 10 · RIR 2", f.state()["target"])
        assertTrue(f.tap("start", "kg" to "8"))
        f.advance(1_500)
        f.tenRepsAndStop("2")
        assertEquals("rest", f.state()["phase"])
        assertEquals("Row", f.state()["exercise"])
        assertEquals("2/2 · 6 kg/cavo · × 12 · RIR 3", f.state()["target"])
        assertEquals("8", f.state()["kg"])
        assertEquals("0", f.state()["canStart"])
        f.finish()
    }

    @Test fun nativeWatchSetsBothBeltSquatLoadsAndStartsOnlyOnExplicitConfirmation() = runTest {
        val plan = P1Day("2026-12-13", "squat", "Squat", listOf(180, 0).map {
            P1Prescription("Belt squat", reps = 10, kg = null, rest = it, rir = "2")
        })
        val f = Flow(this, plan)
        f.phoneTrial()
        // The phone may lose WC reachability before iOS dispatches ON_PAUSE.
        f.watch(false)
        assertTrue(f.wrist.pauseForWatch())
        f.watch(true)
        for (kg in listOf(6, 8)) {
            assertEquals("1", f.state()["backgroundEligible"])
            assertFalse(f.tap("prepare", "kg" to f.state().getValue("kg"), live = true))
            assertTrue(f.tap("load", "kg" to kg.toString()))
            assertFalse(f.tap("start", "kg" to kg.toString()))
            f.advance(1_500)
            assertEquals(kg.toString(), f.state()["kg"])
            assertEquals("1", f.state()["canStart"])
            assertTrue(f.tap("start", "kg" to kg.toString()))
            f.advance(1_500)
            assertTrue(f.wrist.machine?.runningConfirmed == true)
            f.tenRepsAndStop("2")
            if (kg == 6) {
                assertEquals("rest", f.state()["phase"])
                assertEquals("2/2 · × 10 · RIR 2", f.state()["target"])
                assertFalse(f.tap("start", "kg" to "6"))
                f.advance(180_000)
            }
        }
        assertEquals("done", f.state()["phase"])
        assertEquals(listOf(6, 8), f.day.owner.log.sets.map { it.kg })
        assertEquals(listOf(10, 10), f.day.owner.log.sets.map { it.reps })
        assertEquals(listOf("start 2", "stop", "load 6", "start 6", "stop",
            "load 8", "start 8", "stop"), f.radio.writes)
        f.finish()
    }

    @Test fun liveActivityUsesPanelWeightAndDoesNotInventRirForBeltSquats() = runTest {
        val plan = P1Day("2026-12-13", "squat", "Lower", listOf(180, 0).map { rest ->
            P1Prescription("Belt squat", reps = 10, kg = null, rest = rest, rir = "2")
        })
        val f = Flow(this, plan)
        f.watch(false)
        f.phoneTrial()
        f.radio.setAtPanel(6)
        f.advance(1_200)
        val trial = listOf("start 2", "stop")
        assertEquals(trial, f.radio.writes)

        // Live Activity offers prepare, confirm, stop and measured reps only.
        // The target RIR belongs to the prescription, never to the recorded set.
        f.startSet(6)
        f.tenRepsAndStop("", liveOnly = true)
        val first = f.day.owner.log.sets.single()
        val deadline = first.endedAtMs + 180_000L
        assertEquals(deadline.toString(), f.state()["restEnd"])
        f.advance(170_000)
        assertEquals("rest", f.state()["phase"])
        assertEquals("0", f.state()["canStart"])
        f.advance(11_000)
        assertEquals("idle", f.state()["phase"])
        assertEquals(trial + listOf("start 6", "stop"), f.radio.writes)
        f.startSet(6)
        f.tenRepsAndStop("", liveOnly = true)
        f.advance(5_000)
        assertEquals("done", f.state()["phase"])
        assertEquals("0", f.state()["restEnd"])
        assertEquals(trial + listOf("start 6", "stop", "start 6", "stop"), f.radio.writes)
        val sets = f.day.owner.log.sets
        assertEquals(listOf(10, 10), sets.map { it.reps })
        assertTrue(sets.all { it.exercise == "Belt squat" && it.kg == 6 && it.rir == null })
        assertEquals(sets.last().endedAtMs, f.day.owner.until)
        f.finish()
    }

    @Test fun losingJustTheWatchRevokesNativeWritesBeforeTheRadioButNeverRevokesStop() = runTest {
        val f = Flow(this)
        f.phoneTrial()
        val trial = f.radio.writes.toList()
        assertTrue(f.tap("load", "kg" to "8"))
        f.watch(false)
        f.watch(true)
        f.advance(1_500)
        assertEquals(trial, f.radio.writes)
        assertEquals("2", f.state()["kg"])
        assertTrue(f.tap("load", "kg" to "8"))
        f.advance(1_500)
        assertEquals("8", f.state()["kg"])
        assertTrue(f.tap("start", "kg" to "8"))
        f.watch(false)
        f.watch(true)
        f.advance(1_500)
        assertEquals(trial + "load 8", f.radio.writes)
        assertFalse(f.wrist.inFlight)

        // A new hold and explicit confirmation on the native Watch originate
        // a single start message, unlike the two separate Live Activity taps.
        assertTrue(f.tap("start", "kg" to "8"))
        f.advance(1_500)
        assertEquals("active", f.state()["phase"])
        f.radio.counter += 10
        f.advance(1_200)
        assertTrue(f.tap("stop"))
        f.watch(false)
        f.advance(8_000)
        assertEquals(trial + listOf("load 8", "start 8", "stop"), f.radio.writes)
        assertEquals("review", f.state()["phase"])
        assertFalse(f.tap("save", "reps" to "9", "rir" to "2"))
        f.watch(true)
        assertTrue(f.tap("save", "reps" to "9", "rir" to "2"))
        val saved = f.day.owner.log.sets.single()
        assertEquals(9, saved.reps)
        assertEquals("2", saved.rir)
        assertEquals(8, saved.kg)
        assertTrue(f.radio.connected)
        f.finish()
    }

    @Test fun twoSetsOfTenNeedTwoExplicitConfirmationsAndExcludeThePhoneTrial() = runTest {
        val f = Flow(this)
        f.preparePhone()
        f.startSet()
        f.tenRepsAndStop("2")
        assertEquals("rest", f.state()["phase"])
        assertEquals(f.day.owner.until.toString(), f.state()["restEnd"])
        assertFalse(f.tap("prepare", "kg" to "8"))
        val first = listOf("start 2", "stop", "load 8", "start 8", "stop")
        f.advance(35_000)
        assertEquals("idle", f.state()["phase"])
        assertEquals(first, f.radio.writes)
        f.startSet()
        f.tenRepsAndStop("")
        f.advance(35_000)
        assertEquals("done", f.state()["phase"])
        assertFalse(f.tap("prepare", "kg" to "8"))
        assertEquals(first + listOf("start 8", "stop"), f.radio.writes)
        assertEquals(20, f.radio.counter)
        val sets = f.day.owner.log.sets
        assertEquals(listOf(10, 10), sets.map { it.reps })
        assertTrue(sets.all { it.kg == 8 && it.exercise == "Row" })
        assertEquals(listOf("2", null), sets.map { it.rir })
        assertEquals(2, sets.map { it.id }.distinct().size)
        f.finish()
    }

    @Test fun lostRadioDuringSecondSetPreservesOnlyTheConfirmedFirstSet() = runTest {
        val f = Flow(this)
        f.preparePhone()
        f.startSet()
        f.tenRepsAndStop("1")
        assertTrue(f.tap("skip"))
        f.startSet()
        f.radio.counter += 2
        f.advance(1_200)
        assertEquals("2", f.state()["reps"])
        f.radio.connected = false
        f.advance(5_000)
        f.finish()
        assertEquals(3, f.radio.stopAttempts)
        assertEquals("warning", f.state()["phase"])
        assertFalse(f.wrist.armed)
        assertTrue(f.day.uncertain)
        assertNull(f.day.review)
        assertFalse(f.tap("save", "reps" to "2", "rir" to ""))
        assertEquals(10, f.day.owner.log.sets.single().reps)
    }
}
