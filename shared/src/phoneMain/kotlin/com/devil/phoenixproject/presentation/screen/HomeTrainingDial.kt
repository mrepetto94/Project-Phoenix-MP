package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.devil.phoenixproject.domain.model.WorkoutSession
import com.devil.phoenixproject.ui.theme.AccessibilityTheme
import com.devil.phoenixproject.ui.theme.Spacing
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.atStartOfDayIn
import org.jetbrains.compose.resources.stringResource
import projectphoenix.shared.generated.resources.*

internal data class HomeHistory(
    val trainingDays: Set<Int>,
    val lastUsed: Map<String, Long>,
)

/** Calendar days are independent of the active training cycle. Never infer a completed
 *  cycle day from a date, or advance a routine after a gap in the history. */
internal fun homeHistory(
    history: List<WorkoutSession>,
    today: LocalDate,
    zone: TimeZone,
    profileId: String,
): HomeHistory {
    val monday = LocalDate.fromEpochDays(today.toEpochDays() - today.dayOfWeek.ordinal)
    val start = monday.atStartOfDayIn(zone).toEpochMilliseconds()
    val tomorrow = LocalDate.fromEpochDays(today.toEpochDays() + 1).atStartOfDayIn(zone).toEpochMilliseconds()
    val days = mutableSetOf<Int>()
    val recent = mutableMapOf<String, Long>()
    for (session in history) {
        if (session.profileId != profileId || session.timestamp >= tomorrow) continue
        if (session.timestamp >= start) {
            days += Instant.fromEpochMilliseconds(session.timestamp).toLocalDateTime(zone).dayOfWeek.ordinal + 1
        }
        val routine = session.routineId ?: continue
        if (session.timestamp > (recent[routine] ?: Long.MIN_VALUE)) recent[routine] = session.timestamp
    }
    return HomeHistory(days, recent)
}

@Composable
internal fun HomeTrainingFocus(
    title: String,
    detail: String,
    today: LocalDate,
    trainingDays: Set<Int>,
    cycleDay: Int? = null,
    cycleLength: Int = 0,
    completedCycleDays: Set<Int> = emptySet(),
    expanded: Boolean? = null,
    actionLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val inCycle = cycleDay != null && cycleDay in 1..cycleLength
    val scale = LocalDensity.current.fontScale
    val state = expanded?.let {
        stringResource(if (it) Res.string.recent_sessions_state_expanded else Res.string.recent_sessions_state_collapsed)
    }
    val click = if (onClick == null) Modifier else Modifier
        .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
        .semantics { if (state != null) stateDescription = state }
    Row(
        modifier = Modifier.fillMaxWidth().then(click).padding(vertical = Spacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Spacing.small),
        ) {
            if (actionLabel != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(actionLabel, color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
                    if (expanded != null) Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(Spacing.large),
                    )
                }
            }
            Text(
                title, modifier = Modifier.semantics { heading() },
                style = when {
                    scale > 1.15f || title.length > 22 -> MaterialTheme.typography.headlineSmall
                    title.length > 12 -> MaterialTheme.typography.headlineMedium
                    else -> MaterialTheme.typography.headlineLarge
                },
                fontWeight = FontWeight.Bold,
            )
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        // At accessibility sizes keep all information in the text column.
        if (scale <= 1.15f) {
            if (inCycle && cycleDay != null) {
                HomeTrainingDial(cycleDay, cycleLength, completedCycleDays, cycleDay.toString(), "/ $cycleLength",
                    stringResource(Res.string.cycles_day_of, cycleDay, cycleLength))
            } else {
                val label = stringResource(Res.string.home_dial_today)
                HomeTrainingDial(today.dayOfWeek.ordinal + 1, 7, trainingDays, today.day.toString(), label,
                    stringResource(Res.string.home_dial_week, trainingDays.size))
            }
        }
    }
}

/** One sector per day. The longer ticks locate the current day, the inner dots mark
 *  recorded activity even when reduced contrast makes the colours hard to distinguish. */
@Composable
private fun HomeTrainingDial(
    current: Int,
    count: Int,
    recorded: Set<Int>,
    numeral: String,
    caption: String,
    description: String,
) {
    val colors = MaterialTheme.colorScheme
    val success = AccessibilityTheme.colors.success
    Box(
        modifier = Modifier.size(112.dp).clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension * .47f
            val segments = count.coerceIn(1, 60)
            val marks = (56 / segments).coerceIn(1, 36)
            val width = radius * .054f
            for (sector in 0 until segments) {
                val start = sector * count / segments + 1
                val end = (sector + 1) * count / segments
                val active = current in start..end
                val done = recorded.any { it in start..end }
                val ink = when {
                    active -> colors.primary
                    done -> success
                    else -> colors.onSurfaceVariant.copy(alpha = .28f)
                }
                val sectorAngle = 360f / segments
                for (tick in 0 until marks) {
                    val angle = sectorAngle * (sector + (tick + 1f) / (marks + 1f))
                    rotate(angle) {
                        drawLine(
                            color = ink,
                            start = Offset(center.x, center.y - radius),
                            end = Offset(center.x, center.y - radius * if (active) .68f else .79f),
                            strokeWidth = width, cap = StrokeCap.Round,
                        )
                    }
                }
                if (done) rotate(sectorAngle * (sector + .5f)) {
                    drawCircle(success, width * .8f, Offset(center.x, center.y - radius * .56f))
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(numeral, style = MaterialTheme.typography.headlineSmall)
            Text(caption, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        }
    }
}
