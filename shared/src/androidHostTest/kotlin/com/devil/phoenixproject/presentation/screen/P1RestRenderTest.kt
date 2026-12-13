package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Parser
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.presentation.components.PhoenixScreenBackground
import com.devil.phoenixproject.presentation.components.PhoenixScreenDefaults
import com.devil.phoenixproject.testutil.saveDialog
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P1RestRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun routine() = InnodigymP1Routine.from(
        Routine(
            "r", "Pull", createdAt = 0,
            exercises = listOf(
                RoutineExercise(
                    id = "row",
                    exercise = Exercise("Rematore", "Back", equipment = "HANDLES"),
                    orderIndex = 0,
                    weightPerCableKg = 6f,
                    setReps = listOf(12, 8, 6),
                    setRestSeconds = listOf(180, 90, 0),
                ),
            ),
        ),
    )

    @Test fun lastCounterBelongsToCurrentEffortOrItsImmediateRestOnly() {
        val first = routine()
        val rest = first.completeSet(10)
        val next = rest.finishRest()
        assertTrue(first.ownsP1Count(first))
        assertTrue(rest.ownsP1Count(first))
        assertFalse(next.ownsP1Count(first))
        assertFalse(next.completeSet().ownsP1Count(first))
        assertFalse(routine().ownsP1Count(first))
        assertFalse(first.ownsP1Count(null))
    }

    @Test fun standardRest() = rest(ThemeMode.DARK, 1f, "p1-rest")

    @Test @Config(qualifiers = "it-w360dp-h640dp-xhdpi")
    fun largeTextRest() = rest(ThemeMode.LIGHT, 1.3f, "p1-rest-large")

    private fun rest(theme: ThemeMode, scale: Float, file: String) {
        val plan = routine().completeSet(10)
        var skips = 0
        rule.setScreen(theme, scale) {
            PhoenixScreenBackground {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(PhoenixScreenDefaults.ContentPadding),
                    verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.RowSpacing),
                ) {
                    P1RestContent(checkNotNull(plan.current), 125, total = plan.sets.first().restSeconds) { skips++ }
                }
            }
        }
        rule.saveScreen("$file.png")
        rule.onNodeWithContentDescription("125 secondi rimanenti").assertIsDisplayed()
        rule.onNodeWithText("Rematore").assertIsDisplayed()
        rule.onNodeWithText("Serie 2 di 3", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Ripetizioni 8", substring = true).assertIsDisplayed()
        rule.onNodeWithText("6 kg per cavo", substring = true).assertIsDisplayed()
        assertEquals(0, skips)
        rule.onNodeWithText("Salta riposo").performScrollTo().performClick()
        assertEquals(1, skips)
    }

    private fun idle(first: Int, second: Int = first) = InnodigymP1ControlState(
        InnodigymP1Parser.WorkoutTelemetry(6, listOf(first, second, 49, 49), listOf(0, 0), 2, 2),
        mayBeRunning = false,
    )

    @Test fun draftAndPendingAreDistinctFromTheTwoMachineChannels() {
        val machine = mutableStateOf(idle(60))
        val applying = mutableStateOf(false)
        val commands = mutableListOf<InnodigymP1Action>()
        rule.setScreen(ThemeMode.LIGHT) {
            PhoenixScreenBackground {
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(PhoenixScreenDefaults.ContentPadding),
                    verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.RowSpacing),
                ) {
                    P1MachineReadout(machine.value)
                    P1LoadControls(
                        machine.value, null, !applying.value,
                        send = { commands.add(it); applying.value = true },
                        applying = applying.value,
                    ) { _, _ -> }
                }
            }
        }
        val start = rule.onNodeWithText("Avvia · max 10 s")
        rule.onNodeWithText("Come sulla P1 Max").assertIsDisplayed()
        start.assertIsEnabled()
        rule.onNodeWithContentDescription("Aumenta peso").performClick()
        assertTrue(commands.isEmpty())
        rule.onNodeWithText("Sulla P1 Max • 6 kg per cavo", substring = true).assertIsDisplayed()
        rule.onNodeWithText("7", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Da applicare").assertIsDisplayed()
        start.assertIsNotEnabled()
        rule.saveScreen("p1-draft.png")
        rule.onNodeWithText("Applica").performClick()
        rule.onNodeWithText("In attesa della P1 Max…").assertIsDisplayed()
        start.assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(1, commands.size)
            assertEquals(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 70), commands.single())
            machine.value = idle(70, 60)
            applying.value = false
        }
        rule.onNodeWithText("Come sulla P1 Max").assertDoesNotExist()
        rule.onNodeWithText("Connessione interrotta", substring = true).assertIsDisplayed()
        start.assertIsNotEnabled()
        rule.runOnIdle { machine.value = idle(70) }
        rule.onNodeWithText("Come sulla P1 Max").assertIsDisplayed()
        rule.onNodeWithText("Applica").assertDoesNotExist()
        start.assertIsEnabled()
        assertEquals(1, commands.size)
    }

    @Test fun onlyValidPairedReadingsBecomeOneLargeCount() {
        val reading = mutableStateOf(InnodigymP1Count(8, 8, valid = true, settling = false))
        rule.setScreen(ThemeMode.DARK) {
            PhoenixScreenBackground {
                Column(Modifier.padding(PhoenixScreenDefaults.ContentPadding)) {
                    P1CountReadout(reading.value, running = true)
                }
            }
        }
        rule.onNodeWithContentDescription("8 rip.").assertIsDisplayed()
        rule.saveScreen("p1-count.png")
        rule.runOnIdle { reading.value = reading.value.copy(second = 9) }
        rule.onNodeWithContentDescription("8 rip.").assertDoesNotExist()
        rule.onNodeWithText("8 / 9", substring = true).assertIsDisplayed()
        rule.runOnIdle { reading.value = reading.value.copy(valid = false) }
        rule.onNodeWithText("8 / 9", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Conteggio non verificato").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "de-w360dp-h640dp-xhdpi")
    fun compactPanelKeepsStopAndDisconnectVisibleWhenScrolled() {
        val state = idle(60)
        var stops = 0
        var dismissals = 0
        val sent = mutableListOf<InnodigymP1Action>()
        rule.setScreen(ThemeMode.DARK, 1.3f) {
            P1PanelFrame(
                routineName = null, stopEnabled = true,
                onStop = { stops++ }, onDismiss = { dismissals++ },
            ) {
                P1MachineReadout(state)
                P1LoadControls(state, null, true, { sent.add(it) }) { _, _ -> }
            }
        }
        rule.onNodeWithText("Stopp").assertIsDisplayed()
        rule.onNodeWithText("Trennen").assertIsDisplayed()
        rule.onNodeWithContentDescription("Gewicht erhöhen").performClick()
        rule.onNodeWithText("Noch nicht übernommen").assertIsDisplayed()
        rule.saveDialog("p1-panel-large.png")
        rule.onNodeWithText("Start · max. 10 s").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Trennen").assertIsDisplayed()
        rule.onNodeWithText("Stopp").assertIsDisplayed().performClick()
        assertTrue(sent.isEmpty())
        assertEquals(1, stops)
        assertEquals(0, dismissals)
    }
}
