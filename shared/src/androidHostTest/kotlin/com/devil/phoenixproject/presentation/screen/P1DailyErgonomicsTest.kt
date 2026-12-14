package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.testutil.saveScreen
import com.devil.phoenixproject.testutil.setScreen
import com.devil.phoenixproject.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.time.TestTimeSource

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P1DailyErgonomicsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val plan = P1Day("2026-12-13", "legs", "Gambe", listOf(
        P1Prescription("Belt squat", reps = 10, kg = 8, rir = "2"),
    ))
    private val state = P1DailyState(P1Turn(plan.date, "Free", 60, plan = plan), P1Turn(plan.date, "Guest", 90))
        .apply {
            linked = true
            idle = true
            load = P1ObservedLoad(InnodigymP1Mode.Standard, 5)
        }

    @Test fun shortTapNeverStartsAndStopStaysVisibleUntilThereIsARealReadback() {
        val wrist = P1Wrist(state, TestTimeSource()).apply {
            status = mapOf("paired" to "1", "installed" to "1", "reachable" to "1")
        }
        state.load = P1ObservedLoad(InnodigymP1Mode.Standard, 2)
        wrist.enable()
        val commands = wrist.begin()
        fun report(running: Boolean) {
            val phase = if (running) 4 else 2
            wrist.observe(InnodigymP1ControlState(
                InnodigymP1Parser.WorkoutTelemetry(
                    InnodigymP1Mode.Standard.code, listOf(20, 20, 49, 49), listOf(0, 0), phase, phase,
                ), mayBeRunning = running,
            ))
        }
        report(false)
        rule.setScreen(ThemeMode.DARK, 1.3f) {
            P1WatchCheck(wrist) { error("Unexpected dismissal") }
        }
        rule.onNodeWithText("Stop fisico a portata?").assertIsDisplayed()
        val hold = rule.onNodeWithContentDescription("Tieni per avviare", substring = true)
        hold.assertIsDisplayed()
        rule.saveScreen("p1-watch-ready.png")
        hold.performTouchInput { click() }
        rule.runOnIdle {
            check(commands.tryReceive().isFailure)
            check(wrist.phoneCheckStart(wrist.checkRevision))
            check(commands.tryReceive().getOrThrow() is InnodigymP1Action.StartAt)
        }
        rule.onNodeWithText("Stop").assertIsDisplayed()
        rule.onNodeWithText("Ora premi Stop").assertDoesNotExist()
        rule.runOnIdle { report(true) }
        rule.onNodeWithText("Ora premi Stop").assertIsDisplayed()
        rule.saveScreen("p1-watch-stop.png")
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle {
            assertEquals(InnodigymP1Action.Stop, commands.tryReceive().getOrThrow())
            check(!wrist.armed)
            assertEquals(0, state.owner.index)
        }
    }

    @Test fun phoneOnlyUsesTheRealLoadAndDoesNotStartOnApplyOrTap() {
        val wrist = P1Wrist(state, TestTimeSource())
        rule.setScreen(ThemeMode.DARK, 1.3f) {
            P1DailyPanel(state, {}, {}, {}, {}, wrist, { wrist.enable(onPhone = true) }) {}
        }
        rule.onNodeWithText("Comandi su iPhone").performScrollTo().performClick()
        rule.onNodeWithText("Watch", substring = true).assertDoesNotExist()
        fun report(kg: Int, running: Boolean = false, processed: InnodigymP1Action? = null) {
            val phase = if (running) 4 else 2
            state.load = P1ObservedLoad(InnodigymP1Mode.Standard, kg)
            wrist.observe(InnodigymP1ControlState(
                InnodigymP1Parser.WorkoutTelemetry(
                    InnodigymP1Mode.Standard.code, listOf(kg * 10, kg * 10, 49, 49), listOf(0, 0), phase, phase,
                ), mayBeRunning = running, setArmed = processed != null, processed = processed,
            ))
        }
        val commands = rule.runOnIdle {
            check(wrist.phoneOnly)
            val commands = wrist.begin()
            report(2)
            check(wrist.phoneCheckStart(wrist.checkRevision))
            val trial = commands.tryReceive().getOrThrow()
            report(2, running = true)
            check(wrist.stop())
            assertEquals(InnodigymP1Action.Stop, commands.tryReceive().getOrThrow())
            report(2, processed = trial)
            commands
        }
        rule.onNodeWithText("2").assertExists()
        rule.onNodeWithContentDescription("Tieni per avviare", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Imposta 8 kg per cavo").performScrollTo().performClick()
        rule.runOnIdle {
            val load = commands.tryReceive().getOrThrow()
            check(load is InnodigymP1Action.Configure)
            check(commands.tryReceive().isFailure)
            assertEquals(2, state.load?.kg)
            report(8, processed = load)
        }
        val hold = rule.onNodeWithContentDescription("Tieni per avviare · 8", substring = true)
        hold.performScrollTo().assertIsDisplayed()
        rule.saveScreen("p1-solo-phone.png")
        hold.performTouchInput { click() }
        rule.runOnIdle { check(commands.tryReceive().isFailure) }
    }

    @Test fun heavierSetsStayOnTheMachineWithPhoneRecording() {
        val today = plan.copy(sets = listOf(P1Prescription("Squat", reps = 10, kg = 28)))
        val day = P1DailyState(P1Turn(today.date, "Free", 60, plan = today), state.guest)
        val wrist = P1Wrist(day, TestTimeSource())
        val observer = InnodigymP1Observer()
        var elapsed = 0L
        fun report(phase: Int, reps: Int) {
            elapsed += 500
            observer.sample(InnodigymP1Parser.WorkoutTelemetry(
                InnodigymP1Mode.Standard.code, listOf(280, 280, 49, 49), listOf(reps, reps), phase, phase,
            ), elapsed)
            day.reading(observer, elapsed)
        }
        repeat(2) { report(2, 0) }
        rule.setScreen(ThemeMode.LIGHT) {
            P1DailyPanel(day, {}, {}, {}, {}, wrist) {}
        }
        rule.onNodeWithText("28").assertExists()
        rule.onNodeWithText("Imposta il peso sulla P1 Max", substring = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Comandi su iPhone").assertDoesNotExist()
        rule.onNodeWithText("Watch", substring = true).assertDoesNotExist()
        rule.runOnIdle {
            wrist.enable(onPhone = true)
            check(!wrist.enabled)
            repeat(10) { report(4, it + 1) }
            assertEquals(10, day.active?.reps)
            repeat(15) { report(2, 10) }
            val set = requireNotNull(day.draft("2", "Free")?.observed)
            assertEquals(28, set.kg)
            assertEquals(10, set.reps)
        }
    }

    @Test fun unlockingAfterAPhoneSessionKeepsReviewAndRequiresExplicitReconnect() {
        val wrist = P1Wrist(state, TestTimeSource())
        var opens = 0
        fun event(value: Lifecycle.Event) {
            wrist.phoneLifecycle(value, allowHandoff = true, open = { opens++ }, close = {
                wrist.close()
                state.disconnected()
            })
        }
        event(Lifecycle.Event.ON_RESUME)
        assertEquals(1, opens)
        state.manualEntry(1_000L)
        val review = requireNotNull(state.review)
        review.setReps("9")
        review.setKg("5")
        event(Lifecycle.Event.ON_PAUSE)
        repeat(2) { event(Lifecycle.Event.ON_RESUME) }
        assertEquals(1, opens)
        check(state.manual && !state.linked && state.safe && state.review === review)
        assertEquals(9, review.reps)
        rule.setScreen(ThemeMode.DARK) {
            P1DailyPanel(state, {}, {
                state.manual = false
                event(Lifecycle.Event.ON_RESUME)
            }, {}, {}, wrist) {}
        }
        rule.onNodeWithContentDescription("RIR 2").performScrollTo().assertIsEnabled()
        rule.runOnIdle { state.review = null; state.uncertain = true }
        rule.onNodeWithText("Ho verificato che è ferma").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(1, opens) }
        rule.onNodeWithText("Connetti P1 Max").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(2, opens) }
    }

    @Test fun theLargeNumberComesFromTheMachineAndDisappearsWhenReadbackIsLost() {
        rule.setScreen(ThemeMode.DARK, 1.3f) { P1DailyPanel(state, {}, {}, {}, {}) {} }
        rule.onNodeWithText("5").assertIsDisplayed()
        rule.onNodeWithText("Obiettivo", substring = true).assertIsDisplayed()
        rule.onNodeWithText("8 kg per cavo", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Verifica il carico sulla macchina.").performScrollTo().assertIsDisplayed()
        rule.saveScreen("p1-daily-large-target.png")
        rule.runOnIdle { state.load = null }
        rule.onNodeWithText("5").assertDoesNotExist()
        rule.onNodeWithText("8").assertDoesNotExist()
        rule.onNodeWithText("8 kg per cavo", substring = true).assertExists()
    }

    @Test fun oneTapSavesTheFinalSetAndTheReceiptStaysOpenUntilDismissed() {
        state.manual = true
        state.manualEntry(1_000L)
        state.review!!.setReps("9")
        state.review!!.setKg("5")
        var finished = false
        rule.setScreen(ThemeMode.LIGHT, 1.3f) {
            P1DailyPanel(state, { finished = true }, {}, { rir ->
                val set = requireNotNull(state.draft(rir, "Free")?.observed)
                state.turn.append(set)
                state.review = null
                state.pending = null
            }, { error("A completed plan must not be submitted twice") }) {}
        }
        rule.onNodeWithContentDescription("RIR 4+").performScrollTo().assertIsEnabled()
        rule.saveScreen("p1-daily-large-rir.png")
        rule.onNodeWithContentDescription("RIR 2").performScrollTo().performClick()
        rule.onNodeWithText("Chiudi").performScrollTo().assertIsDisplayed()
        rule.runOnIdle {
            val set = state.turn.log.sets.single()
            assertEquals(5, set.kg)
            assertEquals(9, set.reps)
            assertEquals("2", set.rir)
            assertEquals(false, finished)
        }
        rule.onNodeWithText("Chiudi").performClick()
        rule.runOnIdle { assertEquals(true, finished) }
    }
}
