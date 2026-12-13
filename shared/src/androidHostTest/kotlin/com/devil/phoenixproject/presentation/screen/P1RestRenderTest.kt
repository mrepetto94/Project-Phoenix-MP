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
import androidx.compose.material3.Text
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
        mayBeRunning = false, setArmed = true,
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
                    P1LoadControls(
                        machine.value, null, !applying.value,
                        send = { commands.add(it); applying.value = true },
                        applying = applying.value, verified = true,
                    ) { _, _ -> }
                }
            }
        }
        fun start() = rule.onNodeWithText("Avvia serie")
        rule.onNodeWithText("Stop verificato").assertIsDisplayed()
        start().assertIsEnabled()
        rule.onNodeWithText("Sulla P1 Max", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Aumenta peso").performClick()
        assertTrue(commands.isEmpty())
        rule.onNodeWithText("Sulla P1 Max • 6 kg per cavo", substring = true).assertIsDisplayed()
        rule.onNodeWithText("7", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Da applicare").assertIsDisplayed()
        start().assertDoesNotExist()
        rule.saveScreen("p1-draft.png")
        rule.onNodeWithText("Applica").performClick()
        rule.onNodeWithText("In attesa della P1 Max…").assertIsDisplayed()
        start().assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(1, commands.size)
            assertEquals(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 70), commands.single())
            machine.value = idle(70, 60)
            applying.value = false
        }
        rule.onNodeWithText("Stop verificato").assertDoesNotExist()
        rule.onNodeWithText("Connessione interrotta", substring = true).assertIsDisplayed()
        start().assertDoesNotExist()
        rule.runOnIdle { machine.value = idle(70) }
        rule.onNodeWithText("Stop verificato").assertIsDisplayed()
        rule.onNodeWithText("Applica").assertDoesNotExist()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(800)
        start().assertIsEnabled()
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
    fun compactPanelKeepsStopInPlaceAndPreventsDisconnect() {
        var stops = 0
        var dismissals = 0
        rule.setScreen(ThemeMode.DARK, 1.3f) {
            P1PanelFrame(
                routineName = null, stopEnabled = true,
                onStop = { stops++ }, onDismiss = { dismissals++ },
            ) {
                P1ActiveSet(
                    idle(60).copy(mayBeRunning = true, telemetry =
                        InnodigymP1Parser.WorkoutTelemetry(6, listOf(60, 60, 49, 49), listOf(0, 0), 4, 4)),
                    InnodigymP1Count(8, 8, true, false), 120,
                )
                repeat(24) { Text("Row $it") }
            }
        }
        val bounds = rule.onNodeWithText("Stopp").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Trennen").assertDoesNotExist()
        rule.onNodeWithText("Row 23").performScrollTo().assertIsDisplayed()
        assertEquals(bounds, rule.onNodeWithText("Stopp").fetchSemanticsNode().boundsInRoot)
        rule.onNodeWithText("Stopp").assertIsDisplayed().performClick()
        assertEquals(1, stops)
        assertEquals(0, dismissals)
    }

    @Test fun fullScreenStopReviewAndRestAreMutuallyExclusive() {
        val active = idle(60).copy(
            mayBeRunning = true,
            telemetry = InnodigymP1Parser.WorkoutTelemetry(6, listOf(60, 60, 49, 49), listOf(8, 8), 4, 4),
        )
        val phase = mutableStateOf("active")
        val reading = InnodigymP1Count(8, 8, true, false)
        val plan = routine()
        rule.setScreen(ThemeMode.LIGHT) {
            P1PanelFrame(
                "Pull B", phase.value == "active", onStop = { phase.value = "stopping" },
                onDismiss = {}, page = phase.value, allowDismiss = phase.value != "review",
            ) {
                if (phase.value != "rest") P1SetTitle(checkNotNull(plan.current))
                when (phase.value) {
                    "active" -> P1ActiveSet(active, reading, 126)
                    "review" -> P1ReviewSet(reading, 6, true, false, { phase.value = "rest" }, {})
                    "rest" -> P1Recovery(165, 180, 8, 6, plan.completeSet().current, {}, {})
                    else -> Unit
                }
            }
        }
        rule.onNodeWithText("Stop").assertIsDisplayed()
        rule.onNodeWithText("Disconnetti").assertDoesNotExist()
        rule.onNodeWithText("Salva serie").assertDoesNotExist()
        rule.saveScreen("p1-full-active.png")
        rule.onNodeWithText("Stop").performClick()
        rule.runOnIdle { assertEquals("stopping", phase.value); phase.value = "review" }
        rule.onNodeWithText("Stop").assertDoesNotExist()
        rule.onNodeWithText("Avvia serie").assertDoesNotExist()
        rule.onNodeWithText("Salva serie").assertIsDisplayed().assertIsEnabled()
        rule.saveScreen("p1-full-review.png")
        rule.onNodeWithText("Salva serie").performClick()
        rule.onNodeWithContentDescription("165 secondi rimanenti").assertIsDisplayed()
        rule.onNodeWithText("Salva serie").assertDoesNotExist()
        rule.onNodeWithText("Avvia serie").assertDoesNotExist()
        rule.saveScreen("p1-full-rest.png")
    }

    @Test fun twentyKgReadbackOnlyOffersLoggingUntilAControllableLoadIsSelected() {
        var logged = false
        rule.setScreen(ThemeMode.LIGHT) {
            P1PanelFrame(null, false, {}, {}) {
                P1LoadControls(idle(200), null, true, { error("Unexpected P1 command") },
                    verified = true, onManual = { logged = true }) { _, _ -> }
            }
        }
        rule.onNodeWithText("20 kg per cavo", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Avvia serie").assertDoesNotExist()
        rule.onNodeWithText("Applica").assertDoesNotExist()
        rule.onNodeWithText("Registra serie manuale").performClick()
        assertTrue(logged)
    }

    @Test fun lostReleaseDoesNotOfferADeadStopOrAnyRetry() {
        var closed = false
        rule.setScreen(ThemeMode.LIGHT) { P1ReleaseWarning { closed = true } }
        rule.onNodeWithText("Arresto non confermato").assertIsDisplayed()
        rule.onNodeWithText("Stop").assertDoesNotExist()
        rule.onNodeWithText("Riprova").assertDoesNotExist()
        rule.onNodeWithText("Disconnetti").assertDoesNotExist()
        rule.saveScreen("p1-release.png")
        rule.onNodeWithText("Ho verificato che la P1 Max è ferma").performClick()
        assertTrue(closed)
    }

    @Test fun preflightNeedsExplicitConfirmationAfterApplyingTheTestLoad() {
        val workout = P1WorkoutState(null)
        workout.observe(idle(80).copy(setArmed = false))
        workout.checkStop(8)
        val commands = mutableListOf<InnodigymP1Action>()
        rule.setScreen(ThemeMode.LIGHT) {
            P1PanelFrame(null, stopEnabled = false, onStop = {}, onDismiss = {}) {
                P1StopCheck(workout) { commands.add(it) }
            }
        }
        rule.onNodeWithText("Imposta 2 kg per cavo").performClick()
        assertEquals(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 20), commands.single())
        rule.runOnIdle { workout.observe(idle(20).copy(setArmed = false)) }
        rule.onNodeWithText("Avvia prova · 10 s").assertIsNotEnabled()
        rule.saveScreen("p1-check.png")
        rule.onNodeWithText("Ho verificato l’arresto fisico ed è a portata di mano").performClick()
        assertEquals(1, commands.size)
        rule.onNodeWithText("Avvia prova · 10 s").assertIsEnabled().performClick()
        assertEquals(InnodigymP1Action.StartAt(20), commands.last())
    }

    @Test fun preparingAndRunningStaySeparateFromApplyingTheDraft() {
        val state = mutableStateOf(idle(60))
        val commands = mutableListOf<InnodigymP1Action>()
        val waiting = mutableStateOf(false)
        rule.setScreen(ThemeMode.LIGHT) {
            P1PanelFrame(
                routineName = null, stopEnabled = false, onStop = {}, onDismiss = {}, onChoose = {},
            ) {
                P1LoadControls(
                    state.value, null, !waiting.value,
                    send = { commands.add(it); waiting.value = true },
                    applying = waiting.value, verified = true,
                ) { _, _ -> }
            }
        }
        rule.onNodeWithText("Avvia serie").assertIsDisplayed()
        rule.saveScreen("p1-setup.png")
        rule.onNodeWithContentDescription("Aumenta peso").performClick()
        rule.onNodeWithText("Applica").assertIsDisplayed().performClick()
        rule.onNodeWithText("Avvia serie").assertDoesNotExist()
        rule.onNodeWithText("Applica").assertIsNotEnabled()
        rule.runOnIdle {
            state.value = idle(70)
            waiting.value = false
        }
        assertEquals(1, commands.size)
        rule.onNodeWithText("Applica").assertDoesNotExist()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(800)
        rule.onNodeWithText("Avvia serie").assertIsEnabled().performClick()
        assertEquals(2, commands.size)
        assertEquals(InnodigymP1Action.StartSet(70, physicalStopVerified = true), commands.last())
    }
}
