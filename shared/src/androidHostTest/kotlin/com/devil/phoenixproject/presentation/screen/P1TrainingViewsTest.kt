package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Parser
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.presentation.components.PhoenixScreenBackground
import com.devil.phoenixproject.presentation.components.PhoenixScreenDefaults
import com.devil.phoenixproject.testutil.saveScreen
import com.devil.phoenixproject.testutil.setScreen
import com.devil.phoenixproject.ui.theme.ThemeMode
import org.jetbrains.compose.resources.stringResource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import projectphoenix.shared.generated.resources.*
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class P1TrainingViewsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val paired = InnodigymP1Count(8, 8, valid = true, settling = false)
    private val next = InnodigymP1Set(
        exerciseName = "Rematore", setNumber = 2, setCount = 4, reps = 10, durationSeconds = null,
        restSeconds = 90, isBodyweight = false, isWarmup = false, prescribedKg = 9f, kg = 9,
    )

    private fun screen(
        mode: ThemeMode = ThemeMode.LIGHT,
        scale: Float = 1f,
        body: @Composable () -> Unit,
    ) {
        rule.setScreen(mode, scale) {
            PhoenixScreenBackground {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(PhoenixScreenDefaults.ContentPadding),
                    verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.SectionSpacing),
                ) { body() }
            }
        }
    }

    @Test fun pendingStartAndStopAreDistinctFromConfirmedResistance() {
        val telemetry = InnodigymP1Parser.WorkoutTelemetry(6, listOf(80, 80, 49, 49), listOf(8, 8), 2, 2)
        val state = mutableStateOf(InnodigymP1ControlState(telemetry, mayBeRunning = true))
        val seconds = mutableStateOf(37)
        lateinit var warning: String
        lateinit var stopping: String
        screen(ThemeMode.DARK) {
            warning = stringResource(Res.string.p1_stop_warning)
            stopping = stringResource(Res.string.p1_stopping)
            P1SetTitle(next.copy(kg = 8, setNumber = 1))
            P1ActiveSet(state.value, paired, seconds.value)
        }
        rule.onNodeWithText("In attesa della P1 Max…").assertIsDisplayed()
        rule.onNodeWithText("Resistenza attiva").assertDoesNotExist()
        rule.onNodeWithContentDescription("8 rip.").assertDoesNotExist()
        rule.runOnIdle {
            state.value = state.value.copy(telemetry = telemetry.copy(phaseOneRaw = 4, phaseTwoRaw = 4))
        }
        rule.onNodeWithText("Resistenza attiva").assertIsDisplayed()
        rule.onNodeWithContentDescription("8 rip.").assertIsDisplayed()
        rule.onNodeWithText("37 secondi rimanenti").assertIsDisplayed()
        rule.onNodeWithText("8 kg per cavo", substring = true).assertIsDisplayed()
        rule.onNodeWithText(warning).assertIsDisplayed()
        rule.saveScreen("p1-active-set.png")
        rule.runOnIdle { seconds.value = 0 }
        rule.onNodeWithText(stopping).assertIsDisplayed()
        rule.onNodeWithText("Resistenza attiva").assertDoesNotExist()
        rule.onNodeWithText("Salva serie").assertDoesNotExist()
        rule.runOnIdle {
            seconds.value = 12
            state.value = state.value.copy(stopping = true)
        }
        rule.onNodeWithText(stopping).assertIsDisplayed()
        rule.onNodeWithText("12 secondi rimanenti").assertDoesNotExist()
    }

    @Test fun lateReportsCannotOverwriteEditsAndSavingRequiresAnExplicitTap() {
        val reading = mutableStateOf(paired.copy(settling = true))
        val saved = mutableListOf<Int>()
        var setups = 0
        lateinit var more: String
        lateinit var less: String
        screen {
            more = stringResource(Res.string.p1_add_rep)
            less = stringResource(Res.string.p1_remove_rep)
            P1ReviewSet(reading.value, 8, true, false, { saved += it }, { setups++ })
        }
        rule.onNodeWithText("Attendo le ultime ripetizioni…").assertIsDisplayed()
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.runOnIdle { reading.value = paired }
        rule.onNodeWithText("8").assertIsDisplayed()
        rule.onNodeWithContentDescription(more).performClick()
        rule.onNodeWithText("9").assertIsDisplayed()
        rule.onNodeWithContentDescription(less).performClick()
        rule.onNodeWithText("8").assertIsDisplayed()
        rule.onNode(hasSetTextAction()).performTextReplacement("7")
        rule.runOnIdle { reading.value = paired.copy(first = 11, second = 11) }
        rule.onNodeWithText("7").assertIsDisplayed()
        rule.saveScreen("p1-review-set.png")
        rule.onNodeWithText("Scarta serie").performClick()
        rule.runOnIdle {
            assertEquals(1, setups)
            assertTrue(saved.isEmpty())
        }
        rule.onNodeWithText("Salva serie").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals(listOf(7), saved) }
    }

    @Test fun conflictingAndInvalidCountersRequireManualInput() {
        val reading = mutableStateOf(paired.copy(second = 9))
        val saved = mutableListOf<Int>()
        screen(ThemeMode.DARK) {
            P1ReviewSet(reading.value, 8, true, false, { saved += it }, {})
        }
        rule.onNodeWithText("8 / 9", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.saveScreen("p1-review-mismatch.png")
        rule.runOnIdle { reading.value = paired.copy(valid = false) }
        rule.onNodeWithText("Conteggio non verificato", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.runOnIdle { reading.value = paired.copy(first = 0, second = 0) }
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("0")
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("12")
        rule.onNodeWithText("Salva serie").performClick()
        rule.runOnIdle { assertEquals(listOf(12), saved) }
    }

    @Test fun failedSaveRetainsTheOriginalValueAndOnlyAllowsRetry() {
        val saving = mutableStateOf(true)
        var retries = 0
        lateinit var more: String
        screen {
            more = stringResource(Res.string.p1_add_rep)
            P1ReviewSet(
                count = paired, kg = null, ready = true, saving = saving.value,
                onSave = { error("Unexpected new save") }, onSetup = { error("Unexpected reset") },
                saveError = if (saving.value) null else "Errore di salvataggio",
                onRetry = { retries++ }, pendingReps = 6,
            )
        }
        rule.onNodeWithText("Corpo libero").assertIsDisplayed()
        rule.onNodeWithText("6").assertIsDisplayed()
        rule.onNodeWithText("Salva serie").assertIsNotEnabled()
        rule.onNodeWithText("Scarta serie").assertIsNotEnabled()
        rule.runOnIdle { saving.value = false }
        rule.onNodeWithText("Errore di salvataggio").assertIsDisplayed()
        rule.onNodeWithText("6").assertIsDisplayed()
        rule.onNodeWithContentDescription(more).assertIsNotEnabled()
        rule.onNodeWithText("Salva serie").assertDoesNotExist()
        rule.onNodeWithText("Scarta serie").assertIsNotEnabled()
        rule.onNodeWithText("Riprova").performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun restSeparatesActualsFromNextTargetsAndOnlyRequestsClockChanges() {
        val adjustments = mutableListOf<Int>()
        var skips = 0
        screen {
            P1Recovery(75, 90, 8, 8, next, { adjustments += it }, { skips++ })
        }
        rule.onNodeWithContentDescription("75 secondi rimanenti").assertIsDisplayed()
        rule.onNodeWithText("Ultima serie • 8 rip. • 8 kg per cavo").assertIsDisplayed()
        rule.onNodeWithText("Rematore").assertIsDisplayed()
        rule.onNodeWithText("9 kg per cavo • Standard").assertIsDisplayed()
        rule.saveScreen("p1-automatic-rest.png")
        rule.onNodeWithText("−15s").performClick()
        rule.onNodeWithText("+15s").performClick()
        rule.runOnIdle {
            assertEquals(listOf(-15, 15), adjustments)
            assertEquals(0, skips)
        }
        rule.onNodeWithText("Salta riposo").performClick()
        rule.runOnIdle { assertEquals(1, skips) }
    }

    @Test @Config(qualifiers = "de-w360dp-h640dp-xhdpi")
    fun freeRestWithLargeTextHasNoInventedNextSet() {
        var skips = 0
        lateinit var skip: String
        lateinit var target: String
        screen(ThemeMode.DARK, 1.3f) {
            skip = stringResource(Res.string.rest_skip)
            target = stringResource(Res.string.workout_next_set)
            P1Recovery(106, 120, 11, null, null, {}, { skips++ })
        }
        rule.onNodeWithContentDescription("Noch 106 Sekunden").assertIsDisplayed()
        rule.onNodeWithText(target).assertDoesNotExist()
        rule.saveScreen("p1-free-rest-large.png")
        rule.onNodeWithText(skip).performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(1, skips) }
    }
}
