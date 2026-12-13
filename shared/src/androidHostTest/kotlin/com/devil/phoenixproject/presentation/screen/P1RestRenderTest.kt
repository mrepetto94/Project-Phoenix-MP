package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.domain.model.Exercise
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.RoutineExercise
import com.devil.phoenixproject.presentation.components.PhoenixScreenBackground
import com.devil.phoenixproject.presentation.components.PhoenixScreenDefaults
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
                    P1RestContent(checkNotNull(plan.current), 125) { skips++ }
                }
            }
        }
        rule.saveScreen("$file.png")
        rule.onNodeWithContentDescription("125 secondi rimanenti").assertIsDisplayed()
        rule.onNodeWithText("Rematore").assertIsDisplayed()
        rule.onNodeWithText("Serie 2 di 3", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Ripetizioni 8", substring = true).assertIsDisplayed()
        assertEquals(0, skips)
        rule.onNodeWithText("Salta riposo").performClick()
        assertEquals(1, skips)
    }
}
