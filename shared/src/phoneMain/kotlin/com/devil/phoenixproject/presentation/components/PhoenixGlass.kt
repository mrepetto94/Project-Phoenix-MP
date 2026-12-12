package com.devil.phoenixproject.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.devil.phoenixproject.presentation.util.LocalPlatformAccessibilitySettings

/** Reserved for floating controls. Use an opaque material when accessibility requires it. */
@Composable
internal fun Modifier.phoenixGlass(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val base = if (dark) colors.surfaceContainerHigh else colors.surface
    val light = if (dark) colors.onSurface else colors.surface
    if (LocalPlatformAccessibilitySettings.current.reduceTransparency) {
        return clip(shape).background(base).border(1.dp, colors.outline, shape)
    }
    val rim = Brush.linearGradient(
        0f to light.copy(alpha = if (dark) .36f else .96f),
        .38f to colors.outlineVariant.copy(alpha = .22f),
        .71f to light.copy(alpha = if (dark) .06f else .32f),
        1f to colors.outline.copy(alpha = .32f),
    )
    return shadow(6.dp, shape, clip = false, ambientColor = colors.scrim, spotColor = colors.scrim)
        .clip(shape)
        .background(base.copy(alpha = .93f))
        .background(Brush.verticalGradient(listOf(light.copy(alpha = .09f), Color.Transparent, colors.primary.copy(alpha = .035f))))
        .border(1.dp, rim, shape)
}
