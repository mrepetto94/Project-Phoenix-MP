package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.P1ObservedLoad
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
