package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.CycleDay
import com.devil.phoenixproject.domain.model.TrainingCycle
import com.devil.phoenixproject.domain.model.WorkoutSession
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Instant
import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.presentation.components.*
import com.devil.phoenixproject.presentation.util.LocalPlatformAccessibilitySettings
import com.devil.phoenixproject.presentation.util.PlatformAccessibilitySettings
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassPhoneRenderTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun dailyCoachShowsTheNextSetOfflineAndDoesNotStartOrOverrideAnExplicitChoice() {
        val target = P1Prescription("Belt squat", reps = 10, rest = 180, rir = "2")
        val day = P1Day("2026-12-13", "squat", "Squat · 2 × 10", listOf(target, target))
        val plan = mutableStateOf(P1HomePlan(day, 0))
        val routine = Routine("saved", "Upper B", createdAt = 0, exercises = listOf(
            RoutineExercise(id = "row", exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                orderIndex = 0, weightPerCableKg = 6f, setReps = listOf(10, 8)),
        ))
        val connections = mutableListOf<String?>()
        rule.setScreen(ThemeMode.DARK) {
            PhoenixScreenBackground {
                HomeLaunchPad(null, 1, null, null, null, {}, {}, "profile", {}, {}, {}, {},
                    onConnectP1 = { connections.add(it) }, choices = listOf(routine), daily = plan.value)
            }
        }
        rule.onNodeWithText(day.name).assertIsDisplayed()
        rule.onNodeWithText("Belt squat", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Serie 1 di 2", substring = true).assertIsDisplayed()
        rule.saveScreen("glass-coach-today.png")
        rule.runOnIdle { plan.value = P1HomePlan(day, 1) }
        rule.onNodeWithText("Serie 2 di 2", substring = true).assertIsDisplayed()
        rule.saveScreen("glass-coach-resume.png")
        assertEquals(0, connections.size)
        rule.onNodeWithText("Connetti P1 Max").performClick()
        assertEquals(listOf<String?>(null), connections)
        rule.onNodeWithText(day.name).performClick()
        rule.onNodeWithText("Connetti P1 Max").assertIsNotEnabled()
        rule.onNodeWithText(routine.name).performClick()
        rule.runOnIdle { plan.value = P1HomePlan(day, 0) }
        rule.onNodeWithText("Connetti P1 Max").performClick()
        assertEquals(listOf<String?>(null, "saved"), connections)
    }

    @Test fun trainingDialScopesDatesAndRecencyToLocalProfile() {
        fun session(time: String, routine: String, profile: String = "me") = WorkoutSession(
            id = time, timestamp = Instant.parse(time).toEpochMilliseconds(),
            routineId = routine, profileId = profile,
        )
        val monday = session("2026-12-06T23:15:00Z", "rows")
        val tuesday = session("2026-12-08T11:30:00Z", "rows")
        val prior = session("2026-12-06T22:15:00Z", "squat")
        val history = homeHistory(
            listOf(tuesday, monday, prior, session("2026-12-08T10:00:00Z", "rows"),
                session("2026-12-09T08:00:00Z", "press", "someone-else"),
                session("2026-12-11T14:00:00Z", "later")),
            LocalDate(2026, 12, 10), TimeZone.of("Europe/Zurich"), "me",
        )
        assertEquals(setOf(1, 2), history.trainingDays)
        assertEquals(mapOf("rows" to tuesday.timestamp, "squat" to prior.timestamp), history.lastUsed)
    }

    @Test fun cycleAndFreeConnectionAreDistinctExplicitActions() {
        val routine = Routine("rows", "Pull B", createdAt = 0)
        val cycle = TrainingCycle(
            "training", "Push Pull Legs", null, (1..7).map { day ->
                CycleDay("day-$day", "training", day, null, routine.id, false)
            }, 0L, true,
        )
        val request = CycleStartRequest(routine.id, cycle.id, 5)
        val independent = Routine(
            "separate", "Upper B", createdAt = 0,
            exercises = listOf(RoutineExercise(
                id = "row", exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                orderIndex = 0, weightPerCableKg = 6f, setReps = listOf(10, 8),
            )),
        )
        var selections = 0
        val connections = mutableListOf<String?>()
        val launches = mutableListOf<CycleStartRequest>()
        rule.setScreen(ThemeMode.LIGHT) {
            PhoenixScreenBackground {
                Box(Modifier.fillMaxSize()) {
                    HomeLaunchPad(
                        cycle, 5, "Pull B", routine, request, { launches.add(it) }, {}, "profile", {}, {}, {},
                        { selections++ }, onConnectP1 = { connections.add(it) }, completedCycleDays = setOf(1, 2, 3, 4),
                        choices = listOf(independent, independent.copy(id = routine.id, name = routine.name)),
                    )
                }
            }
        }
        rule.onNodeWithText("Giorno 5 di 7").assertIsDisplayed()
        rule.saveScreen("glass-cycle.png")
        rule.onNodeWithText("Pull B").performClick()
        assertEquals(1, selections)
        assertEquals(0, launches.size)
        assertEquals(0, connections.size)
        rule.onNodeWithText("Connetti P1 Max").performClick()
        assertEquals(listOf<String?>(null), connections)
        assertEquals(0, launches.size)
        rule.onNodeWithText("Allenamento libero").performClick()
        rule.onNodeWithText("Connetti P1 Max").assertIsNotEnabled()
        rule.onNodeWithText("Upper B").performClick()
        rule.onNodeWithText("Routine salvata senza modifiche del ciclo.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Anteprima").performClick()
        rule.onNodeWithText("Serie 1 • 10 rip. • 6 kg per cavo • 60s recupero").assertIsDisplayed()
        assertEquals(listOf<String?>(null), connections)
        assertEquals(0, launches.size)
        rule.saveScreen("glass-cycle-p1.png")
        rule.onNodeWithText("Anteprima").performClick()
        rule.onNodeWithText("Connetti P1 Max").performClick()
        assertEquals(listOf<String?>(null, independent.id), connections)
        assertEquals(0, launches.size)
        rule.onNodeWithText("Avvia ciclo su Phoenix Trainer").performClick()
        assertEquals(listOf(request), launches)
        assertEquals(listOf<String?>(null, independent.id), connections)
    }

    @Test fun choosingRoutineIsOfflineUntilExplicitConnect() {
        val selections = mutableListOf<String?>()
        val routine = Routine(
            "sample", "Upper A", createdAt = 0,
            exercises = listOf(
                RoutineExercise(
                    id = "row",
                    exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                    orderIndex = 0,
                    weightPerCableKg = 6f,
                    setReps = listOf(10, 8),
                ),
            ),
        )
        rule.setScreen(ThemeMode.DARK) {
            PhoenixScreenBackground {
                Box(Modifier.fillMaxSize()) {
                    HomeLaunchPad(null, 1, null, null, null, {}, {}, "profile", {}, {}, {}, {},
                        onConnectP1 = { selections.add(it) }, choices = listOf(routine),
                        lastUsed = mapOf(routine.id to 1_794_000_000_000L))
                }
            }
        }
        rule.onNodeWithText("Scegli Upper A").assertIsDisplayed()
        rule.onNodeWithText("Allenamento libero").performClick()
        rule.onNodeWithText("Connetti P1 Max").assertIsNotEnabled()
        rule.onNodeWithText("Ultima seduta", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Upper A").performClick()
        rule.onNodeWithText("2 serie", substring = true).assertIsDisplayed()
        rule.saveScreen("glass-routine.png")
        rule.onNodeWithText("Anteprima").performClick()
        rule.onNodeWithText("Serie 1 • 10 rip. • 6 kg per cavo • 60s recupero").assertIsDisplayed()
        rule.onNodeWithText("Serie 2 • 8 rip. • 6 kg per cavo").assertIsDisplayed()
        rule.saveScreen("glass-routine-preview.png")
        rule.onNodeWithText("Anteprima").performClick()
        rule.onNodeWithText("10 rip.", substring = true).assertDoesNotExist()
        assertEquals(0, selections.size)
        rule.onNodeWithText("Connetti P1 Max").performClick()
        assertEquals(listOf<String?>("sample"), selections)
        rule.onNodeWithText("Altre opzioni").performClick()
        rule.onNodeWithText("Cicli").performScrollTo().assertIsDisplayed()
    }

    @Test fun tabRoundTripRestoresThePlanIdButNeverReusesARemovedRoutine() {
        val plan = Routine("pull", "Pull B", createdAt = 0, exercises = listOf(
            RoutineExercise(
                id = "row", exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                orderIndex = 0, weightPerCableKg = 6f, setReps = listOf(10, 8),
            ),
        ))
        val visible = mutableStateOf(true)
        val choices = mutableStateOf(listOf(plan))
        val sent = mutableListOf<String?>()
        rule.setScreen(ThemeMode.LIGHT) {
            val holder = rememberSaveableStateHolder()
            if (visible.value) holder.SaveableStateProvider("home") {
                HomeLaunchPad(
                    null, 1, null, null, null, {}, {}, "profile", {}, {}, {}, {},
                    onConnectP1 = { sent.add(it) }, choices = choices.value,
                )
            }
        }
        rule.onNodeWithText("Allenamento libero").performClick()
        rule.onNodeWithText("Pull B").performClick()
        rule.onNodeWithText("Anteprima").assertIsDisplayed()
        rule.runOnIdle { visible.value = false }
        rule.runOnIdle {
            choices.value = listOf(plan.copy(name = "Pull B2"))
            visible.value = true
        }
        rule.onNodeWithText("Pull B2").assertIsDisplayed()
        assertEquals(emptyList<String?>(), sent)
        rule.onNodeWithText("Connetti P1 Max").performClick()
        rule.runOnIdle { choices.value = emptyList() }
        rule.onNodeWithText("Allenamento libero").assertIsDisplayed()
        rule.onNodeWithText("Connetti P1 Max").performClick()
        rule.runOnIdle { assertEquals(listOf("pull", null), sent) }
    }

    @Test fun mostRecentRoutineCanBeChosenOfflineAndConnectStaysWithinReachWhileScrolling() {
        val sent = mutableListOf<String?>()
        val first = Routine("a", "Push A", createdAt = 0, exercises = listOf(
            RoutineExercise(
                id = "row", exercise = Exercise("Row", "Back", equipment = "HANDLES"),
                orderIndex = 0, weightPerCableKg = 6f, setReps = listOf(10, 8),
            ),
        ))
        val second = first.copy(id = "b", name = "Pull B")
        rule.setScreen(ThemeMode.LIGHT) {
            PhoenixScreenBackground {
                HomeLaunchPad(
                    null, 1, null, null, null, {}, {}, "profile", {}, {}, {}, {},
                    onConnectP1 = { sent.add(it) }, choices = listOf(first, second),
                    lastUsed = mapOf(first.id to 100L, second.id to 200L),
                ) {
                    items(40) { Text("Record $it") }
                }
            }
        }
        val button = rule.onNodeWithText("Connetti P1 Max")
        val initial = button.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Scegli Pull B").performClick()
        assertEquals(0, sent.size)
        rule.onNodeWithText("Anteprima").performClick()
        rule.onNodeWithText("Serie 1", substring = true).assertIsDisplayed()
        rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToIndex(35)
        assertEquals(initial, button.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        button.performClick()
        assertEquals(listOf<String?>("b"), sent)
    }

    @Test fun previewCombinesOnlyConsecutiveIdenticalSets() {
        val first = InnodigymP1Set(
            exerciseName = "Row", setNumber = 1, setCount = 4, reps = 10, durationSeconds = null,
            restSeconds = 60, isBodyweight = false, isWarmup = false, prescribedKg = 6f, kg = 6,
        )
        val second = first.copy(setNumber = 2)
        val press = first.copy(exerciseName = "Press")
        assertEquals(listOf(0..1), previewSetRuns(listOf(first, second)))
        assertEquals(listOf(0..0, 1..1, 2..2), previewSetRuns(listOf(first, press, second)))
        for (changed in listOf(
            second.copy(reps = 8), second.copy(restSeconds = 90), second.copy(isWarmup = true),
            second.copy(kg = 7), second.copy(setNumber = 1),
        )) {
            assertEquals(listOf(0..0, 1..1), previewSetRuns(listOf(first, changed)))
        }
    }

    @Test @Config(qualifiers = "de-w360dp-h640dp-xhdpi")
    fun previewLargeTextShowsBodyweightAndUnsupportedLoad() {
        val exercise = RoutineExercise(
            id = "row", exercise = Exercise("Rudern", "Back", equipment = "HANDLES"),
            orderIndex = 0, weightPerCableKg = 6.5f, setReps = listOf(8, 8, 8),
        )
        val plank = exercise.copy(
            id = "plank", exercise = Exercise("Plank", "Core", isBodyweightOverride = true),
            orderIndex = 1, setReps = listOf(10), duration = 25,
        )
        val plan = InnodigymP1Routine.from(Routine("r", "Demo", exercises = listOf(exercise, plank), createdAt = 0))
        rule.setScreen(ThemeMode.LIGHT, 1.3f) {
            PhoenixScreenBackground {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(PhoenixScreenDefaults.ContentPadding)) {
                    P1RoutinePreview(plan)
                }
            }
        }
        rule.saveScreen("glass-routine-preview-large.png")
        rule.onNodeWithText("3 Sätze × 8 Wdh.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Zulässige Last für diesen Satz wählen.").assertIsDisplayed()
        rule.onNodeWithText("25s • Körpergewicht").assertIsDisplayed()
        rule.onNodeWithText("kg pro Kabel", substring = true).assertDoesNotExist()
    }

    @Test fun lightHome() = home(ThemeMode.LIGHT, "glass-light")
    @Test fun darkHome() = home(ThemeMode.DARK, "glass-dark")
    @Test @Config(qualifiers = "de-w360dp-h640dp-xhdpi")
    fun narrowSolidHome() = home(ThemeMode.DARK, "glass-large", 1.3f)

    private fun home(theme: ThemeMode, name: String, scale: Float = 1f) {
        var launches = 0
        var connections = 0
        rule.setScreen(theme, scale) {
            CompositionLocalProvider(
                LocalPlatformAccessibilitySettings provides PlatformAccessibilitySettings(reduceTransparency = scale > 1f),
            ) {
                PhoenixScreenBackground {
                    Column(Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.padding(PhoenixScreenDefaults.ContentPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(Res.string.home_dial_today), Modifier.weight(1f),
                                style = MaterialTheme.typography.headlineMedium)
                        }
                        Box(Modifier.weight(1f)) {
                            HomeLaunchPad(null, 1, null, null, null, {}, { launches++ }, "profile", {}, {}, {}, {},
                                onConnectP1 = { connections++ })
                        }
                        val profile = stringResource(Res.string.cd_profile)
                        PhoenixBottomNavigationBar("home", true, false, stringResource(Res.string.tab_stats),
                            "Analytics", "Home", profile, "Switch", null, {}, {}, {}, {})
                    }
                }
            }
        }
        rule.saveScreen("$name.png")
        if (scale == 1f) rule.onNodeWithText("Conferma le ripetizioni per salvare ogni serie.").assertIsDisplayed()
        val action = rule.onNodeWithText(if (scale > 1f) "P1 Max verbinden" else "Connetti P1 Max")
        val bounds = action.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
        action.performClick()
        assertEquals(1, connections)
        assertEquals(0, launches)
        rule.onNodeWithText("Just Lift", ignoreCase = true).assertDoesNotExist()
        rule.onNodeWithText(if (scale > 1f) "Weitere Optionen" else "Altre opzioni").performScrollTo().performClick()
        rule.onNodeWithText("Just Lift", ignoreCase = true).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(bounds, action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        assertEquals(1, launches)
    }

    @Test fun modeSelectionDoesNotSendCommands() {
        val sent = mutableListOf<InnodigymP1Action>()
        val idle = InnodigymP1ControlState(
            InnodigymP1Parser.WorkoutTelemetry(6, listOf(20,20,49,49), listOf(0,0), 2,2), false,
        )
        rule.setScreen(ThemeMode.DARK) {
            PhoenixScreenBackground {
                Column(Modifier.padding(PhoenixScreenDefaults.ContentPadding),
                    verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.RowSpacing)) {
                    Text(stringResource(Res.string.p1_trainer_name), style = MaterialTheme.typography.headlineSmall)
                    P1LoadControls(idle, null, true, { sent.add(it) }) { _, _ -> }
                }
            }
        }
        rule.saveScreen("glass-p1.png")
        rule.onNodeWithText("Standard").assertIsDisplayed()
        rule.onNodeWithText("Eccentrica").assertDoesNotExist()
        rule.onNodeWithText("Modalità").assertIsDisplayed().performClick()
        rule.onNodeWithText("Eccentrica").assertIsDisplayed()
        rule.onNodeWithText("Puoi avviare una serie solo in Standard", substring = true).assertIsDisplayed()
        rule.saveScreen("glass-p1-expanded.png")
        assertEquals(0, sent.size)
        rule.onNodeWithText("Eccentrica").performClick()
        rule.onNodeWithText("Eccentrica").assertIsDisplayed()
        rule.onNodeWithText("Standard").assertDoesNotExist()
        rule.onNodeWithText("10").assertIsDisplayed()
        assertEquals(0, sent.size)
    }
}
