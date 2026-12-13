package com.devil.phoenixproject.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.devil.phoenixproject.presentation.util.LocalPlatformAccessibilitySettings

/** Reserved for floating controls. Use an opaque material when accessibility requires it. */
@Composable
internal fun Modifier.phoenixGlass(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val base = if (dark) colors.surfaceContainerHigh else colors.surface
    if (LocalPlatformAccessibilitySettings.current.reduceTransparency) {
        return clip(shape).background(base.copy(alpha = 1f)).border(1.dp, colors.outline, shape)
    }

    // Keep the reading area neutral. Concentrate the reflections on opposing edges.
    val light = if (dark) colors.onSurface else colors.surfaceContainerLowest
    val outline = colors.outline
    val rim = remember(light, outline, dark) {
        Brush.linearGradient(
            0f to light.copy(alpha = if (dark) .48f else .98f),
            .24f to light.copy(alpha = if (dark) .16f else .54f),
            .49f to outline.copy(alpha = .24f),
            .74f to light.copy(alpha = if (dark) .08f else .38f),
            .94f to light.copy(alpha = if (dark) .32f else .92f),
            1f to outline.copy(alpha = .28f),
        )
    }
    val tint = colors.primary
    val fill = remember(base, light, tint, dark) {
        val body = base.copy(alpha = .92f)
        Brush.verticalGradient(
            0f to light.copy(alpha = if (dark) .11f else .46f).compositeOver(body),
            .28f to body,
            .78f to body,
            1f to tint.copy(alpha = .055f).compositeOver(body),
        )
    }
    return shadow(4.dp, shape, clip = false, ambientColor = colors.scrim, spotColor = colors.scrim)
        .clip(shape)
        .background(fill)
        .border(1.dp, rim, shape)
}
