package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.ConnectionState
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
                        Column(
                            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(PhoenixScreenDefaults.ContentPadding),
                            verticalArrangement = Arrangement.spacedBy(PhoenixScreenDefaults.SectionSpacing),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(Res.string.external_workouts), Modifier.weight(1f),
                                    style = MaterialTheme.typography.headlineSmall)
                                ConnectionStatusIndicator(ConnectionState.Disconnected, scale > 1f) {}
                            }
                            WeeklyComplianceStrip(emptyList(), null)
                            HomeLaunchPad(null, 1, null, null, null, {}, { launches++ }, "profile", {}, {}, {}, {},
                                onConnectP1 = { connections++ })
                            Column {
                                PhoenixSectionTitle(stringResource(Res.string.home_recent_activity))
                                PhoenixMutedText(stringResource(Res.string.home_no_recent_workouts))
                            }
                        }
                        val profile = stringResource(Res.string.cd_profile)
                        PhoenixBottomNavigationBar("home", true, false, stringResource(Res.string.tab_stats),
                            "Analytics", "Home", "Insights", profile, "Switch", "Settings", null, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        rule.saveScreen("$name.png")
        rule.onNodeWithText("P1 Max", substring = true).assertIsDisplayed().performClick()
        assertEquals(1, connections)
        assertEquals(0, launches)
        rule.onNodeWithText("Just Lift", ignoreCase = true).assertIsDisplayed().performClick()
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
        rule.onNodeWithText("Eccentrica").performClick()
        rule.onNodeWithText("10").assertIsDisplayed()
        assertEquals(0, sent.size)
    }
}
