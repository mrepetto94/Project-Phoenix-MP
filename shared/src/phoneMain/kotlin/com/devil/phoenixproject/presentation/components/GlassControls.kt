package com.devil.phoenixproject.presentation.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Routes and machine state always belong to the shared shell. UIKit receives just
 * the current presentation and dispatches the same actions as the Compose controls.
 * A single mutable selection in Kotlin means a cancelled navigation cannot leave
 * the indicator pointing at a different tab.
 */
class GlassControls internal constructor(
    val labels: List<String>,
    val spokenLabels: List<String>,
    val selectedIndex: Int,
    val accentArgb: Int,
    val badgeArgb: Int = 0,
    val dark: Boolean,
    val compact: Boolean,
    val reduceMotion: Boolean,
    val profileActionLabel: String = "",
    val connectionSymbol: String = "",
    private val actions: List<() -> Unit>,
    private val switchProfile: (() -> Unit)? = null,
) {
    fun activate(index: Int) {
        actions.getOrNull(index)?.invoke()
    }

    fun showProfiles() {
        switchProfile?.invoke()
    }
}

// Null on other platforms, on older iOS hosts and in isolated screen previews.
internal val LocalGlassControls = staticCompositionLocalOf<(@Composable (GlassControls, Modifier) -> Unit)?> { null }
