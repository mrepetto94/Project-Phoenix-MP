package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.testutil.saveScreen
import com.devil.phoenixproject.testutil.setScreen
import com.devil.phoenixproject.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P1DailyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val day = P1Day("2026-12-13", "pull", "Pull B", List(3) {
        P1Prescription("Rematore", 9, 20, 180, "2", "Due maniglie")
    })
    private val owner = P1Turn(day.date, "Free", 60, plan = day)
    private val guest = P1Turn(day.date, "Free", 90)
    private val state = P1DailyState(owner, guest)
    private val sensor = InnodigymP1Observer()
    private var clock = 0L
    private val epoch = currentTimeMillis() - 2_000
    private fun report(phase: Int, n: Int, kg: Int = 20): String? {
        clock += 400L
        sensor.sample(InnodigymP1Parser.WorkoutTelemetry(
            6, listOf(kg * 10, kg * 10, 49, 49), listOf(n, n), phase, phase,
        ), clock)
        return state.reading(sensor, epoch + clock)
    }
    private fun finish(n: Int) {
        repeat(2) { report(2, 0) }
        report(4, 1)
        report(4, n)
        repeat(2) { report(2, n) }
    }
    @Test fun correctedRepsAlwaysNeedAnotherTap() {
        finish(7)
        val review = requireNotNull(state.review)
        assertNull(review.choose("2"))
        assertEquals("2", review.queued)
        assertNull(state.draft("2", "Free"))
        repeat(20) { assertNull(report(2, 8)) }
        assertNull(review.queued)
        assertEquals("8", review.count)
        val saved = state.draft(requireNotNull(review.choose("1")), "Free")!!
        assertEquals(8, saved.reps)
        assertEquals(9, saved.plannedReps)
        assertEquals("1", saved.observed?.rir)
        assertNull(state.draft("1", "Free"))
    }
    @Test fun earlyTapYieldsOnceAfterSettledReports() {
        finish(9)
        state.review!!.choose("")
        assertEquals(listOf(""), List(22) { report(2, 9) }.filterNotNull())
        val draft = state.draft("", "Free")!!
        assertNull(draft.observed!!.rir)
        assertEquals(20, draft.kgPerCable)
        assertEquals(epoch + 2400L, draft.endedAtMs)
        owner.append(draft.observed!!)
        assertEquals(172, owner.remaining(draft.endedAtMs + 8000))
    }
    @Test fun noSwitchMidSetAndNeverAttributeAGuestToOwner() {
        state.guestName = "Ospite"
        repeat(2) { report(2, 1) }
        state.swap()
        assertSame(guest, state.turn)
        report(4, 2)
        state.swap()
        assertSame(guest, state.turn)
        repeat(20) { report(2, 4) }
        state.swap()
        assertSame(guest, state.turn)
        guest.append(state.draft("3", "Free")!!.observed!!)
        state.review = null
        state.pending = null
        state.swap()
        assertSame(owner, state.turn)
        assertTrue(owner.log.sets.isEmpty())
        assertEquals(3, guest.log.sets.single().reps)
        assertEquals(0L, owner.until)
        assertTrue(guest.until > epoch)
    }
    @Test fun signalLossInvalidatesCountersAndDoesNotCommit() {
        finish(6)
        state.review!!.choose("3")
        state.disconnected()
        assertNull(state.review!!.queued)
        assertNull(state.review!!.reps)
        assertNull(state.draft("3", "Free"))
        assertTrue(owner.log.sets.isEmpty())
    }
    @Test fun manualFallbackNeverGuessesRepsOrLoadFromPlan() {
        state.manual = true
        state.manualEntry(epoch)
        val check = state.review!!
        assertFalse(check.ready)
        check.setReps("9")
        assertFalse(check.ready)
        check.setKg("76")
        assertFalse(check.ready)
        check.setKg("16")
        assertEquals(16, state.draft("4+", "Free")!!.kgPerCable)
    }
    @Test fun renderPanelReviewRestAndHandoff() {
        state.guestName = "Ospite"
        repeat(2) { report(2, 0, 8) }
        rule.setScreen(ThemeMode.LIGHT) {
            P1DailyPanel(state, {}, {}, {
                val draft = state.draft(it, "Free")!!
                owner.append(draft.observed!!)
                state.review = null
                state.pending = null
            }, {}) {}
        }
        rule.onNodeWithText("Verifica il carico sulla macchina.").assertIsDisplayed()
        rule.saveScreen("p1-day-ready.png")
        rule.runOnIdle { finish(8); repeat(16) { report(2, 8) } }
        rule.onNodeWithText("Quante ne avevi ancora?").assertIsDisplayed()
        rule.saveScreen("p1-day-rir.png")
        rule.onNodeWithContentDescription("RIR 2").performScrollTo().performClick()
        rule.onNodeWithText("Recupero").assertIsDisplayed()
        rule.saveScreen("p1-day-rest.png")
        rule.onNodeWithText("Passa a Ospite").performScrollTo().performClick()
        rule.onNodeWithText("Serie libera").assertIsDisplayed()
        rule.saveScreen("p1-day-guest.png")
        assertEquals("2", owner.log.sets.single().rir)
        assertTrue(guest.log.sets.isEmpty())
    }
}
