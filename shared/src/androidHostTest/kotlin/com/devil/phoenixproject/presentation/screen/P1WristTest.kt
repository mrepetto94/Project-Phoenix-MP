package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Parser
import com.devil.phoenixproject.data.ble.P1ObservedLoad
import com.devil.phoenixproject.data.ble.P1ObservedSet
import kotlinx.coroutines.channels.Channel
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class P1WristTest {
    private val clock = TestTimeSource()
    private val now = 1_000_000L
    private val today = "2026-12-13"
    private val labels = P1WristLabels("Free", "kg", "Enable", "Check", "Stop on machine")
    private val standard = InnodigymP1Mode.Standard
    private val trial = InnodigymP1Action.StartAt(20)
    private val stop = InnodigymP1Action.Stop
    private val day = P1DailyState(P1Turn(today, "Free", 60), P1Turn(today, "Guest", 90)).apply {
        linked = true
        idle = true
        load = P1ObservedLoad(standard, 2)
    }
    private val connected = mapOf("paired" to "1", "installed" to "1", "reachable" to "1")
    private val wrist = P1Wrist(day, clock) { now }.apply { status = connected }
    private val saved = mutableListOf<String>()
    private var serial = 0
    private fun state() = wrist.snapshot(labels)
    private fun send(action: String, vararg extras: Pair<String, String>, token: String = state()["token"].orEmpty(),
                     id: String = "msg-${++serial}",
                     origin: String = if (action == "prepare" || action == "confirm") "live" else "native"): Boolean {
        val fields = mapOf("action" to action, "id" to id, "token" to token, "origin" to origin) +
            (if (origin == "native") mapOf("heartbeat" to "pulse") else emptyMap()) + extras
        val budget = if (origin == "native" && action in setOf("checkStart", "checkLoad", "start", "load"))
            mapOf("budgetMs" to "1400") else emptyMap()
        return wrist.receive(budget + fields) { saved += it }
    }

    private fun report(
        kg: Int = 2, running: Boolean = false, armed: Boolean = false, processed: InnodigymP1Action? = null,
        otherKg: Int = kg,
    ): Boolean {
        val phase = if (running) 4 else 2
        return wrist.observe(InnodigymP1ControlState(
            InnodigymP1Parser.WorkoutTelemetry(
                standard.code, listOf(kg * 10, otherKg * 10, 49, 49), listOf(0, 0), phase, phase,
            ), mayBeRunning = running, processed = processed, setArmed = armed,
        ))
    }

    private fun beginTrial(): Channel<InnodigymP1Action> {
        wrist.enable()
        val commands = wrist.begin()
        assertFalse(report())
        assertTrue(wrist.probe.checking)
        assertTrue(wrist.phoneCheckStart(wrist.checkRevision))
        val check = assertIs<InnodigymP1Action.StartAt>(commands.tryReceive().getOrThrow())
        assertEquals(20, check.expectedRawLoad)
        assertTrue(check.valid!!.invoke())
        assertFalse(report(running = true))
        return commands
    }

    private fun arm(): Channel<InnodigymP1Action> {
        val commands = beginTrial()
        assertTrue(wrist.stop())
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertTrue(report(armed = true, processed = trial))
        assertTrue(wrist.armed)
        assertNull(day.review)
        assertEquals(0, day.owner.index)
        return commands
    }

    @Test fun phoneOnlyUsesLocalConfirmationAndNeverGrantsTheWatchOrActivityControl() {
        wrist.status = emptyMap()
        wrist.enable(onPhone = true)
        val commands = wrist.begin()
        report()
        assertNull(wrist.phoneGrant())
        assertTrue(wrist.phoneCheckStart(wrist.checkRevision))
        commands.tryReceive().getOrThrow()
        report(running = true)
        assertTrue(wrist.stop())
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertTrue(report(armed = true, processed = trial))
        val grant = requireNotNull(wrist.phoneGrant())
        assertFalse(wrist.pauseForWatch())
        wrist.status = connected
        assertEquals("offline", state()["phase"])
        assertFalse(send("start", "kg" to "2"))
        assertFalse(send("prepare", "kg" to "2"))
        assertFalse(wrist.phoneLoad(grant, 11))
        assertTrue(wrist.phoneLoad(grant, 8))
        val load = assertIs<InnodigymP1Action.Configure>(commands.tryReceive().getOrThrow())
        assertTrue(load.valid!!.invoke())
        assertFalse(wrist.phoneStart(grant))
        report(8, armed = true, processed = load)
        day.load = P1ObservedLoad(standard, 8)
        assertFalse(wrist.phoneStart(grant))
        val current = requireNotNull(wrist.phoneGrant())
        assertTrue(wrist.phoneStart(current))
        val start = assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
        assertTrue(start.valid!!.invoke())
        assertFalse(wrist.phoneStart(current))
        assertEquals("1", state()["canStop"])
        assertTrue(wrist.stop())
        assertFalse(start.valid!!.invoke())
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun phoneHoldCannotSurviveAChangedReadingStaleRadioOrDroppedLease() {
        wrist.enable(onPhone = true)
        val commands = wrist.begin()
        report()
        assertTrue(wrist.phoneCheckStart(wrist.checkRevision))
        commands.tryReceive().getOrThrow()
        report(running = true)
        wrist.stop()
        commands.tryReceive().getOrThrow()
        report(armed = true, processed = trial)
        val grant = requireNotNull(wrist.phoneGrant())
        report(armed = true, otherKg = 4)
        assertNull(wrist.phoneGrant())
        report(armed = true)
        assertFalse(wrist.phoneStart(grant))
        val beforeGap = requireNotNull(wrist.phoneGrant())
        clock += 1_301.milliseconds
        assertFalse(wrist.phoneStart(beforeGap))
        report(armed = true)
        assertFalse(wrist.phoneStart(beforeGap))
        val beforeClose = requireNotNull(wrist.phoneGrant())
        assertTrue(commands.tryReceive().isFailure)
        wrist.close()
        assertFalse(wrist.phoneLoad(beforeClose, 4))
        assertFalse(wrist.phoneStart(beforeClose))
    }

    @Test fun nativeEnableOpensOnlyTheLocalStopCheckAndNeverTogglesItOff() {
        val before = state()
        assertEquals("1", before["canEnable"])
        assertEquals("0", before["preflight"])
        assertFalse(send("enable", origin = "live"))
        assertFalse(send("enable", "kg" to "8"))
        assertTrue(send("enable"))
        assertNotEquals(before["token"], state()["token"])
        assertTrue(wrist.preflight)
        assertEquals("1", state()["preflight"])
        assertEquals("0", state()["canEnable"])
        assertFalse(send("enable"))
        val commands = wrist.begin()
        report()
        assertFalse(wrist.probe.physicalReady)
        assertFalse(send("load", "kg" to "8"))
        assertFalse(send("start", "kg" to "2"))
        assertFalse(wrist.armed)
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun watchCannotEnterControlDuringRestHandoffOrOnAnOldConnection() {
        val token = state().getValue("token")
        day.owner.until = now + 30_000
        assertEquals("0", state()["canEnable"])
        assertFalse(send("enable"))
        day.owner.until = 0
        assertFalse(send("enable", token = token))
        day.guestName = "Guest"
        assertFalse(send("enable"))
        day.guestName = ""
        wrist.status = connected + ("reachable" to "0")
        assertFalse(send("enable"))
        wrist.status = connected
        day.manual = true
        assertFalse(send("enable"))
        day.manual = false
        day.disconnected()
        assertFalse(send("enable"))
        assertFalse(wrist.enabled)
    }

    @Test fun onlyAnAlreadyVerifiedWatchCanContinueAfterLock() {
        assertEquals("0", state()["backgroundEligible"])
        assertFalse(wrist.pauseForWatch())
        val commands = arm()
        val token = state().getValue("token")
        assertTrue(wrist.pauseForWatch())
        assertTrue(wrist.retained)
        assertEquals("1", state()["backgroundEligible"])
        assertFalse(send("start", "kg" to "2", token = token))
        assertFalse(send("prepare", "kg" to "2", origin = "live"))
        assertTrue(send("load", "kg" to "6"))
        val write = assertIs<InnodigymP1Action.Configure>(commands.tryReceive().getOrThrow())
        assertTrue(write.valid!!.invoke())
        wrist.resumeOnPhone()
        assertFalse(write.valid!!.invoke())
        assertFalse(wrist.retained)
        wrist.close()
        assertFalse(wrist.pauseForWatch())
    }

    @Test fun aGuestOrMissingWatchCannotKeepControlWhileLocked() {
        arm()
        wrist.status = connected + ("installed" to "0")
        assertFalse(wrist.pauseForWatch())
        wrist.status = connected
        day.guestName = "Guest"
        assertFalse(wrist.pauseForWatch())
        day.guestName = ""
        clock += 1301.milliseconds
        assertFalse(wrist.pauseForWatch())
    }

    @Test fun workoutCannotStartOrBypassTheLiveCheck() {
        wrist.enable()
        val commands = wrist.begin()
        assertFalse(report())
        assertEquals("0", state()["canStart"])
        assertFalse(send("start", "kg" to "2"))
        assertFalse(send("load", "kg" to "8"))
        assertFalse(wrist.phoneCheckStart("old-revision"))
        assertTrue(commands.tryReceive().isFailure)
        assertTrue(wrist.phoneCheckStart(wrist.checkRevision))
        val check = assertIs<InnodigymP1Action.StartAt>(commands.tryReceive().getOrThrow())
        assertEquals(20, check.expectedRawLoad)
        assertTrue(check.valid!!.invoke())
        assertFalse(report(running = true))
        assertEquals("1", state()["canStop"])
        assertFalse(report(processed = trial))
        assertTrue(wrist.preflight)
        assertFalse(wrist.armed)
        assertFalse(send("start", "kg" to "2"))
        assertTrue(saved.isEmpty())
    }

    @Test fun unattestedWristStopReleasesButCannotUnlockControls() {
        val commands = beginTrial()
        assertTrue(send("stop"))
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertFalse(report(armed = true, processed = trial))
        assertFalse(wrist.armed)
        assertTrue(wrist.preflight)
        assertFalse(send("prepare", "kg" to "2"))
        assertFalse(send("start", "kg" to "2"))
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun delayedNativeIntentCannotUseAnotherFullTimeoutAtTheBluetoothWriter() {
        wrist.enable()
        val commands = wrist.begin()
        report()
        assertFalse(send("checkStart", "budgetMs" to "0"))
        assertFalse(send("checkStart", "budgetMs" to "1401"))
        assertTrue(send("checkStart", "budgetMs" to "450"))
        val request = assertIs<InnodigymP1Action.StartAt>(commands.tryReceive().getOrThrow())
        assertTrue(request.valid!!.invoke())
        clock += 451.milliseconds
        assertFalse(request.valid!!.invoke())
    }

    @Test fun eligibilityTracksRealCableReadbackAndNeverCarriesAcrossChecks() {
        wrist.enable()
        val commands = wrist.begin()
        report(kg = 8)
        assertTrue(wrist.canCheckLoad)
        assertFalse(wrist.canCheckStart)
        assertFalse(send("checkLoad", "kg" to "2"))
        assertFalse(send("checkStart"))
        val old = wrist.checkRevision
        assertTrue(wrist.phoneCheckLoad(old))
        val write = assertIs<InnodigymP1Action.Configure>(commands.tryReceive().getOrThrow())
        assertTrue(write.checkOnly && write.valid!!.invoke())
        report(kg = 2, otherKg = 8, processed = write)
        assertFalse(wrist.canCheckStart)
        report()
        assertFalse(wrist.phoneCheckStart(old))
        assertFalse(send("checkStart", "kg" to "2"))
        assertFalse(send("checkStart", origin = "live"))
        clock += 1301.milliseconds
        assertFalse(wrist.phoneCheckStart(wrist.checkRevision))
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun onlyAFreshNativeStopAfterActiveReadbackProvesTheCheck() {
        wrist.enable()
        val commands = wrist.begin()
        report()
        assertTrue(send("checkStart"))
        val check = assertIs<InnodigymP1Action.StartAt>(commands.tryReceive().getOrThrow())
        val beforeRunning = state().getValue("token")
        report(running = true)
        assertTrue(wrist.checkRunning)
        assertNotEquals(beforeRunning, state()["token"])
        assertTrue(send("stop", "verifiedPress" to "1", token = beforeRunning))
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertFalse(check.valid!!.invoke())
        assertFalse(report(armed = true, processed = check))
        assertFalse(wrist.armed)
        assertFalse(wrist.probe.physicalReady)
        // The previous attempt's cable counts still have to settle.
        assertFalse(send("checkStart"))
        clock += 6.seconds
        report()
        assertTrue(send("checkStart"))
        val second = assertIs<InnodigymP1Action.StartAt>(commands.tryReceive().getOrThrow())
        report(running = true)
        assertTrue(send("stop", "verifiedPress" to "1", origin = "live"))
        assertEquals(stop, commands.tryReceive().getOrThrow())
        assertFalse(report(armed = true, processed = second))
        assertFalse(wrist.armed)
    }

    @Test fun aFreshReportAndASeparateConfirmationAreRequiredWithinEightSeconds() {
        val commands = arm()
        val original = state().getValue("token")
        assertFalse(send("confirm", "kg" to "2"))
        assertTrue(send("prepare", "kg" to "2"))
        val prepared = state().getValue("token")
        assertNotEquals(original, prepared)
        assertEquals("1", state()["canConfirm"])
        assertFalse(send("start", "kg" to "2"))
        assertFalse(send("confirm", "kg" to "2", token = original))
        clock += 8.seconds
        report(armed = true)
        assertFalse(send("confirm", "kg" to "2", token = prepared))
        assertEquals("0", state()["canConfirm"])
        assertTrue(commands.tryReceive().isFailure)
        assertTrue(send("prepare", "kg" to "2"))
        assertTrue(send("confirm", "kg" to "2"))
        val start = assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
        assertEquals(20, start.expectedRawLoad)
        assertTrue(start.physicalStopVerified)
        assertTrue(requireNotNull(start.valid).invoke())
        clock += 1401.milliseconds
        assertFalse(requireNotNull(start.valid).invoke())
    }

    @Test fun staleTelemetryAndStaleTokensBlockCommandsEvenAfterReconnection() {
        val commands = arm()
        val old = state().getValue("token")
        clock += 1301.milliseconds
        assertEquals("0", state()["canLoad"])
        assertFalse(send("start", "kg" to "2"))
        report(armed = true)
        assertEquals("1", state()["canStart"])
        assertFalse(send("load", "kg" to "3", token = old))
        assertTrue(commands.tryReceive().isFailure)
        val current = state().getValue("token")
        wrist.close()
        assertFalse(wrist.armed)
        assertFalse(day.uncertain)
        val reopened = arm()
        assertFalse(send("start", "kg" to "2", token = current))
        assertTrue(reopened.tryReceive().isFailure)
    }

    @Test fun unsupportedTargetsOfferManualGuidanceWithoutOpeningTheTrialOrMovingTheMachine() {
        val hints = labels.copy(manualLoad = "Use the machine")
        for (kg in listOf(1, 11, 75)) {
            day.owner = P1Turn(today, "Free", 60, plan = P1Day(today, "legs", "Legs",
                listOf(P1Prescription("Belt squat", kg = kg))))
            assertFalse(wrist.targetSupported)
            assertEquals("Use the machine", wrist.snapshot(hints)["hint"])
            assertEquals("0", state()["canEnable"])
            assertFalse(send("enable"))
            wrist.enable()
            assertFalse(wrist.enabled)
            day.owner.until = now + 10_000
            assertEquals("rest", state()["phase"])
            assertEquals("Use the machine", wrist.snapshot(hints)["hint"])
        }
    }

    @Test fun anArmedSessionCannotLoadOrStartAnUnsupportedNextSetButStillAllowsReview() {
        val plan = P1Day(today, "legs", "Legs", listOf(
            P1Prescription("Squat", kg = 2), P1Prescription("Row", kg = 12),
        ))
        day.owner = P1Turn(today, "Free", 60, plan = plan)
        val commands = arm()
        val ready = state().getValue("token")
        day.owner.append(P1RecordedSet("s", "Squat", 2, 10, "2", "Standard", false, false, now, ""))
        day.owner.until = 0
        assertFalse(wrist.targetSupported)
        assertEquals("0", state()["canLoad"])
        assertEquals("0", state()["canStart"])
        assertFalse(send("load", "kg" to "10"))
        assertFalse(send("start", "kg" to "2", token = ready))
        assertFalse(send("start", "kg" to "2"))
        assertTrue(commands.tryReceive().isFailure)
        day.manualEntry(now)
        requireNotNull(day.review).setKg("12")
        assertTrue(send("save", "reps" to "9", "rir" to "2"))
        assertEquals(listOf("2"), saved)
    }

    @Test fun bothCablesTheReadbackAndThePlannedLoadMustAgree() {
        day.owner = P1Turn(today, "Free", 60, plan = P1Day(today, "a", "A", listOf(P1Prescription("Row", kg = 8))))
        val commands = arm()
        assertEquals("1", state()["canLoad"])
        assertEquals("0", state()["canStart"])
        assertFalse(send("start", "kg" to "2"))
        assertFalse(send("start", "kg" to "8"))
        assertFalse(send("load", "kg" to "1"))
        assertFalse(send("load", "kg" to "11"))
        assertTrue(send("load", "kg" to "8"))
        val load = assertIs<InnodigymP1Action.Configure>(commands.tryReceive().getOrThrow())
        assertEquals(80, load.rawLoad)
        assertEquals(20, load.previousDeciKg)
        assertEquals(standard, load.mode)
        assertFalse(send("start", "kg" to "8"))
        report(kg = 8, armed = true, processed = load)
        assertFalse(send("start", "kg" to "8"))
        day.load = P1ObservedLoad(standard, 8)
        report(kg = 8, armed = true, otherKg = 7)
        assertFalse(send("start", "kg" to "8"))
        report(kg = 8, armed = true)
        assertFalse(send("start", "kg" to "7"))
        assertTrue(send("start", "kg" to "8"))
        assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
    }

    @Test fun stopPreemptsAnInFlightStartEvenWithThePreviousRevision() {
        val commands = arm()
        val token = state().getValue("token")
        assertTrue(send("start", "kg" to "2", token = token))
        val start = assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
        assertNotEquals(token, state()["token"])
        assertEquals("1", state()["canStop"])
        assertTrue(send("stop", token = token))
        assertFalse(requireNotNull(start.valid).invoke())
        assertEquals(stop, commands.tryReceive().getOrThrow())
        report(armed = true, running = true, processed = stop)
        assertEquals(stop, wrist.pending)
        assertEquals("1", state()["canStop"])
        assertFalse(send("start", "kg" to "2"))
        report(armed = true, processed = start)
        assertNull(wrist.pending)
        assertEquals("idle", state()["phase"])
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun disconnectWhileStartingCancelsTheActionAndRequiresAPhysicalCheck() {
        val commands = arm()
        assertTrue(send("start", "kg" to "2"))
        val start = assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
        wrist.close()
        assertTrue(day.uncertain)
        assertFalse(requireNotNull(start.valid).invoke())
        assertEquals("warning", state()["phase"])
        assertFalse(send("start", "kg" to "2"))
        assertFalse(report(armed = true))
        assertTrue(commands.tryReceive().isClosed)
        assertTrue(saved.isEmpty())
    }

    @Test fun nativeGrantDoesNotSurviveAnOfflineOnlineBounceOrAnUnpair() {
        for (field in connected.keys) {
            val commands = arm()
            assertTrue(send("load", "kg" to "8"))
            val queued = assertIs<InnodigymP1Action.Configure>(commands.tryReceive().getOrThrow())
            val valid = requireNotNull(queued.valid)
            wrist.status = connected.toMap()
            assertTrue(valid())
            wrist.status = connected + (field to "0")
            assertFalse(valid(), field)
            wrist.status = connected
            assertFalse(valid(), field)
            wrist.close()
        }
    }

    @Test fun offlineNativeCommandsCannotImpersonateTheLiveActivityOrPreventItsStop() {
        val commands = arm()
        wrist.status = connected + ("reachable" to "0")
        assertFalse(send("start", "kg" to "2"))
        assertFalse(send("start", "kg" to "2", origin = "live"))
        assertFalse(send("load", "kg" to "8", origin = "live"))
        assertFalse(send("confirm", "kg" to "2", origin = "native"))
        assertFalse(send("prepare", "kg" to "2", origin = "unknown"))
        assertTrue(commands.tryReceive().isFailure)
        assertTrue(send("prepare", "kg" to "2"))
        assertTrue(send("confirm", "kg" to "2"))
        val queued = assertIs<InnodigymP1Action.StartSet>(commands.tryReceive().getOrThrow())
        wrist.status = connected
        wrist.status = emptyMap()
        assertTrue(requireNotNull(queued.valid).invoke())
        assertTrue(send("stop", token = "old", origin = "live"))
        assertEquals(stop, commands.tryReceive().getOrThrow())
    }

    @Test fun onlySettledRepsCanBeCorrectedAndSavedOnce() {
        val sample = P1ObservedSet(1, day.load, 0, 7000, 8, 8)
        val review = P1Check(now, sample = sample)
        day.review = review
        assertEquals("0", state()["canSave"])
        assertFalse(send("save", "reps" to "9", "rir" to "2"))
        review.update(sample.copy(settled = true))
        assertEquals("1", state()["canSave"])
        for (invalid in listOf("0", "1000", "")) assertFalse(send("save", "reps" to invalid, "rir" to "2"))
        assertFalse(send("save", "reps" to "9", "rir" to "5"))
        assertEquals(8, review.reps)
        val token = state().getValue("token")
        assertTrue(send("save", "reps" to "9", "rir" to "4+", token = token, id = "confirmed"))
        assertEquals(9, review.reps)
        assertFalse(send("save", "reps" to "9", "rir" to "4+", token = token, id = "confirmed"))
        assertFalse(send("save", "reps" to "9", "rir" to "4+", token = token))
        assertEquals(listOf("4+"), saved)
    }

    @Test fun onlyTheNativeWatchCanRetryTheExactFailedDraftOnceWithoutEditsOrMotorWrites() {
        val commands = arm()
        day.manualEntry(now)
        val check = requireNotNull(day.review)
        check.setKg("8")
        check.setReps("9")
        val old = state().getValue("token")
        val draft = requireNotNull(day.draft("4+", "Free"))
        day.saving = true
        assertEquals("busy", state()["phase"])
        assertFalse(send("retrySave"))
        day.saving = false
        assertEquals("retrySave", state()["phase"])
        assertEquals("0", state()["canSave"])
        assertFalse(send("retrySave", origin = "live"))
        assertFalse(send("retrySave", token = old))
        assertFalse(send("retrySave", "rir" to "0"))
        assertFalse(send("retrySave", "reps" to "1"))
        assertFalse(send("save", "reps" to "1", "rir" to "0"))
        assertFalse(send("skip"))
        assertFalse(send("enable"))
        assertFalse(send("load", "kg" to "8"))
        assertFalse(send("start", "kg" to "2"))
        assertTrue(wrist.pauseForWatch())
        val token = state().getValue("token")
        assertTrue(send("retrySave", token = token, id = "retry"))
        assertFalse(send("retrySave", token = token))
        assertFalse(send("retrySave", id = "retry"))
        assertTrue(day.pending === draft)
        assertEquals(9, draft.observed?.reps)
        assertEquals(listOf("4+"), saved)
        assertTrue(commands.tryReceive().isFailure)
    }

    @Test fun retryCannotFollowAReplacedDraftOrBypassUnsafeState() {
        day.manualEntry(now)
        requireNotNull(day.review).apply { setKg("8"); setReps("9") }
        day.draft("1", "Free")
        val old = state().getValue("token")
        day.pending = null
        day.draft("", "Free")
        assertFalse(send("retrySave", token = old))
        day.uncertain = true
        assertEquals("warning", state()["phase"])
        assertFalse(send("retrySave"))
        day.uncertain = false
        day.idle = false
        assertFalse(send("retrySave"))
        day.idle = true
        assertTrue(send("retrySave"))
        assertEquals(listOf(""), saved)
        day.owner = P1Turn(today, "Free", 60)
        assertFalse(send("retrySave"))
    }

    @Test fun manualCountWithoutRirAndSkipAreScopedToTheCurrentSet() {
        day.manualEntry(now)
        val check = requireNotNull(day.review)
        check.setKg("8")
        assertNull(check.reps)
        assertTrue(send("save", "reps" to "6", "rir" to ""))
        assertEquals(listOf(""), saved)
        assertEquals(6, check.reps)
        day.review = null
        day.owner.until = now + 30_000L
        val rest = state()
        assertEquals("rest", rest["phase"])
        assertEquals(day.owner.until.toString(), rest["restEnd"])
        assertTrue(send("skip", id = "skip"))
        assertEquals(0L, day.owner.until)
        day.owner.until = now + 40_000L
        assertFalse(send("skip", id = "skip"))
        assertFalse(send("skip", token = rest.getValue("token")))
        assertEquals(now + 40_000L, day.owner.until)
    }

    @Test fun duoDisablesMotorControlsAndGuestTurnExposesNoSnapshot() {
        day.guestName = "Guest"
        wrist.enable()
        assertFalse(wrist.enabled)
        val owner = state()
        assertEquals("0", owner["canStart"])
        day.swap()
        assertTrue(day.guestTurn)
        assertEquals(mapOf("phase" to "offline"), state())
        assertFalse(send("start", "kg" to "2", token = owner.getValue("token")))
        assertFalse(send("skip"))
        assertFalse(send("stop"))
        assertFalse(send("save", "reps" to "8", "rir" to "1"))
        assertTrue(saved.isEmpty())
    }
}
