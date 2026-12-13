package com.devil.phoenixproject.presentation.screen

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.devil.phoenixproject.domain.model.ConnectionState
import com.devil.phoenixproject.presentation.components.GlassControls
import com.devil.phoenixproject.presentation.components.LocalGlassControls
import com.devil.phoenixproject.presentation.navigation.BottomNavItem
import com.devil.phoenixproject.presentation.util.LocalPlatformAccessibilitySettings
import com.devil.phoenixproject.presentation.util.PlatformAccessibilitySettings
import com.devil.phoenixproject.testutil.setScreen
import com.devil.phoenixproject.ui.theme.ThemeMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Exercise the data handed to UIKit without a peripheral or any machine calls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-w390dp-h844dp-xhdpi")
class GlassControlsContractTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun nativeBarReflectsRoutesAndSharesActionsWithTheSolidFallback() {
        val selected = mutableStateOf(BottomNavItem.HOME)
        val solid = mutableStateOf(false)
        val outputs = mutableListOf<String>()
        val badge = Color(0xFF197146)
        lateinit var connection: GlassControls
        lateinit var dock: GlassControls
        rule.setScreen(ThemeMode.DARK) {
            CompositionLocalProvider(
                LocalPlatformAccessibilitySettings provides PlatformAccessibilitySettings(
                    reduceMotion = true, reduceTransparency = solid.value,
                ),
                LocalGlassControls provides { bar, modifier ->
                    SideEffect {
                        if (bar.connectionSymbol.isEmpty()) dock = bar else connection = bar
                    }
                    Spacer(modifier)
                },
            ) {
                Column {
                    ConnectionStatusIndicator(ConnectionState.Disconnected, true) { outputs += "pair" }
                    PhoenixBottomNavigationBar(
                        selected.value.route, selected.value == BottomNavItem.HOME, false, "Analisi",
                        "Analytics", "Home", "Profile", "Switch", badge,
                        { outputs += "analytics" }, { outputs += "home" },
                        { outputs += "profile" }, { outputs += "switch" },
                    )
                }
            }
        }
        rule.runOnIdle {
            assertTrue(outputs.isEmpty())
            assertTrue(dock.dark && dock.reduceMotion)
            assertEquals(1, dock.selectedIndex)
            assertEquals(badge.toArgb(), dock.badgeArgb)
            assertEquals(listOf("Analytics", "Home", "Profile"), dock.spokenLabels)
            assertEquals("Switch", dock.profileActionLabel)
            dock.activate(-1)
            dock.activate(3)
            dock.labels.indices.forEach(dock::activate)
            dock.showProfiles()
            assertEquals(listOf("analytics", "home", "profile", "switch"), outputs)
            assertEquals(1, dock.selectedIndex)
            connection.activate(0)
            assertEquals("pair", outputs.last())
            selected.value = BottomNavItem.ANALYTICS
        }
        rule.runOnIdle {
            assertEquals(0, dock.selectedIndex)
            solid.value = true
        }
        rule.onNodeWithContentDescription("Profile").assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals("profile", outputs.last()) }
    }
}
