package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import com.devil.phoenixproject.ui.theme.Spacing
import com.devil.phoenixproject.ui.theme.workoutCounterStyle

/** Keep the time and live count on one line, including when the user enlarges the text.
 * Only the digits are width-limited. Instructions and labels keep their full font scale. */
@Composable
internal fun WorkoutMetric(
    value: String,
    modifier: Modifier = Modifier,
    style: TextStyle = workoutCounterStyle,
    color: Color = MaterialTheme.colorScheme.onSurface,
) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // Budget the same width for every tabular digit so that the clock never shuffles.
        val units = value.length * .66f - value.count { it == ':' } * .3f
        val limit = with(LocalDensity.current) { (maxWidth / units.coerceAtLeast(1f)).toSp() }
        val size = if (limit < style.fontSize) limit else style.fontSize
        Text(
            value,
            modifier = modifier,
            style = style.copy(fontSize = size, lineHeight = size * 1.15f, fontFeatureSettings = "tnum"),
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** A compact dial unrolled beneath the clock. Its five major ticks bound the quarters
 * of the planned break, including seconds already spent finishing the previous set. */
@Composable
internal fun RestScale(remaining: Int, total: Int) {
    if (total <= 0) return
    val colors = MaterialTheme.colorScheme
    val fraction = (remaining.toFloat() / total).coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxWidth().height(Spacing.large)) {
        val stroke = Spacing.extraSmall.toPx()
        val inset = stroke / 2
        val width = (size.width - stroke).coerceAtLeast(0f)
        val cursor = inset + fraction * width
        repeat(41) { index ->
            val x = inset + width * (index / 40f)
            if (kotlin.math.abs(x - cursor) < stroke * 1.5f) return@repeat
            val length = if (index % 10 == 0) size.height * .6f else size.height * .26f
            drawLine(
                color = if (x < cursor) colors.primary else colors.outlineVariant,
                start = Offset(x, center.y - length / 2),
                end = Offset(x, center.y + length / 2),
                strokeWidth = stroke * .58f,
                cap = StrokeCap.Round,
            )
        }
        drawLine(
            color = colors.primary,
            start = Offset(cursor, inset),
            end = Offset(cursor, size.height - inset),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
