package com.devil.phoenixproject.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

/**
 * Theme helper functions for consistent styling across screens.
 */

/** The top wash joins the header. Keep reading and control surfaces opaque. */
@Composable
fun screenBackgroundBrush(): Brush {
    val colors = MaterialTheme.colorScheme
    val base = colors.surfaceContainerLowest.copy(alpha = 1f)
    val dark = base.luminance() < 0.5f
    return Brush.verticalGradient(
        0f to base,
        .28f to colors.primary.copy(alpha = if (dark) .042f else .027f).compositeOver(base),
        .74f to base,
        1f to colors.tertiary.copy(alpha = if (dark) .03f else .018f).compositeOver(base),
    )
}

/** A light accent wash marks the end of a workout without obscuring its metrics. */
@Composable
fun celebrationBackgroundBrush(): Brush {
    val colors = MaterialTheme.colorScheme
    val base = colors.surfaceContainerLowest
    return Brush.verticalGradient(listOf(colors.primary.copy(alpha = .10f).compositeOver(base), base))
}
