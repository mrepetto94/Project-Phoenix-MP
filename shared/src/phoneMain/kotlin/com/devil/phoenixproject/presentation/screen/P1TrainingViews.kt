package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.ui.theme.AccessibilityTheme
import com.devil.phoenixproject.ui.theme.Spacing
import org.jetbrains.compose.resources.stringResource
import projectphoenix.shared.generated.resources.*

/** The session owns both clocks and Stop. A timeout on screen cannot confirm that resistance ended. */
@Composable
internal fun P1ActiveSet(
    state: InnodigymP1ControlState,
    count: InnodigymP1Count?,
    remaining: Int?,
    stopping: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val awaitingStop = state.stopping || stopping || (remaining != null && remaining <= 0)
    val confirmed = state.mayBeRunning && state.runningConfirmed
    val unconfirmed = !state.stopping && !state.mayBeRunning && !state.canConfigure
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
        Text(
            stringResource(
                when {
                    unconfirmed -> Res.string.p1_control_failed
                    awaitingStop -> Res.string.p1_stopping
                    confirmed -> Res.string.p1_running
                    else -> Res.string.p1_awaiting_machine
                },
            ),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            color = when {
                unconfirmed -> colors.error
                awaitingStop -> AccessibilityTheme.colors.warning
                else -> colors.primary
            },
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (unconfirmed) return@Column
        P1MachineReadout(state)
        // Counts may still belong to the prior effort until the first running packet arrives.
        if (confirmed && count != null) P1CountReadout(count, running = true)
        if (!awaitingStop && remaining != null) {
            Text(
                stringResource(Res.string.rest_seconds_remaining, remaining),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                textAlign = TextAlign.Center,
            )
        }
        Text(
            stringResource(Res.string.p1_stop_warning),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Only symmetric, settled, positive counts can become suggestions. A manual edit wins over later
 * telemetry. Pending writes and failed retries always show the original submitted count. */
@Composable
internal fun P1ReviewSet(
    count: InnodigymP1Count?,
    kg: Int?,
    ready: Boolean,
    saving: Boolean,
    onSave: (Int) -> Unit,
    onSetup: () -> Unit,
    saveError: String? = null,
    onRetry: (() -> Unit)? = null,
    pendingReps: Int? = null,
) {
    var edited by remember { mutableStateOf<String?>(null) }
    val settling = count?.settling == true
    val suggestion = count?.takeIf {
        !it.settling && it.valid && it.first == it.second && it.first in 1..999
    }?.first
    val frozen = saving || saveError != null || pendingReps != null
    val canEdit = ready && !settling && !frozen
    val value = pendingReps?.toString() ?: edited ?: suggestion?.toString().orEmpty()
    val reps = value.toIntOrNull()?.takeIf { it in 1..999 }
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val prompt = stringResource(Res.string.p1_actual_reps)
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
        Column(
            Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.large)
                .padding(Spacing.medium),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.small),
        ) {
            Text(prompt, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            ) {
                FilledTonalIconButton(
                    onClick = {
                        focus.clearFocus()
                        if (reps != null && reps > 1) edited = (reps - 1).toString()
                    },
                    enabled = canEdit && reps != null && reps > 1,
                    modifier = Modifier.size(Spacing.huge + Spacing.small),
                ) {
                    Icon(Icons.Default.Remove, stringResource(Res.string.p1_remove_rep))
                }
                BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val style = MaterialTheme.typography.displayLarge
                    val size = with(LocalDensity.current) { (maxWidth / 2.2f).toSp() }
                        .let { if (it < style.fontSize) it else style.fontSize }
                    val digits = style.copy(
                        fontSize = size, lineHeight = size * 1.15f, textAlign = TextAlign.Center,
                        fontFeatureSettings = "tnum", color = colors.onSurface,
                    )
                    BasicTextField(
                        value = value,
                        onValueChange = { input ->
                            if (canEdit && input.length <= 3 && input.all { it in '0'..'9' }) edited = input
                        },
                        enabled = canEdit,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                        textStyle = digits,
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge)
                            .semantics { contentDescription = prompt },
                        decorationBox = { field ->
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (value.isEmpty()) Text(
                                    "–", style = digits, color = colors.onSurfaceVariant,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                                field()
                            }
                        },
                    )
                }
                FilledTonalIconButton(
                    onClick = {
                        focus.clearFocus()
                        edited = ((reps ?: 0) + 1).toString()
                    },
                    enabled = canEdit && (reps ?: 0) < 999,
                    modifier = Modifier.size(Spacing.huge + Spacing.small),
                ) {
                    Icon(Icons.Default.Add, stringResource(Res.string.p1_add_rep))
                }
            }
            Text(
                p1LoadLabel(kg),
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (saveError != null) {
            Text(
                saveError, color = colors.error, style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else if (!frozen && suggestion == null) {
            val reason = when {
                settling -> stringResource(Res.string.p1_wait_reps)
                count == null -> null
                count.valid && count.first != count.second ->
                    stringResource(Res.string.p1_counters, count.first, count.second)
                else -> stringResource(Res.string.p1_unverified)
            }
            val instruction = if (!settling && reps == null) stringResource(Res.string.p1_enter_reps) else null
            val note = listOfNotNull(reason, instruction).joinToString("\n")
            if (note.isNotBlank()) Text(
                note,
                style = MaterialTheme.typography.bodyMedium,
                color = if (count != null && !settling) AccessibilityTheme.colors.warning else colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (saveError != null && onRetry != null) {
            PhoenixButton(
                stringResource(Res.string.action_retry), onRetry, Modifier.fillMaxWidth(),
                style = PhoenixButtonStyle.Primary, enabled = !saving, loading = saving,
                height = Spacing.huge + Spacing.small,
            )
        } else {
            PhoenixButton(
                stringResource(Res.string.save_set),
                {
                    focus.clearFocus()
                    if (canEdit && reps != null) onSave(reps)
                },
                Modifier.fillMaxWidth(),
                style = PhoenixButtonStyle.Primary, icon = Icons.Default.Check,
                enabled = canEdit && reps != null, loading = saving, height = Spacing.huge + Spacing.small,
            )
        }
        TextButton(
            onClick = {
                focus.clearFocus()
                onSetup()
            },
            enabled = canEdit,
            modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge),
        ) {
            Text(stringResource(Res.string.p1_end_review), textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun p1LoadLabel(kg: Int?): String =
    if (kg == null) stringResource(Res.string.label_bodyweight)
    else "$kg " + stringResource(Res.string.weight_kg_per_cable)

/** Only changes the rest clock. The owner returns to setup when it expires or is skipped. */
@Composable
internal fun P1Recovery(
    remaining: Int,
    total: Int,
    lastReps: Int,
    lastKg: Int?,
    next: InnodigymP1Set?,
    onAdjust: (Int) -> Unit,
    onSkip: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val seconds = remaining.coerceAtLeast(0)
    val description = stringResource(Res.string.rest_seconds_remaining, seconds)
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(Res.string.p1_rest),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurfaceVariant,
            )
            WorkoutMetric(
                value = formatRestTime(seconds),
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            RestScale(seconds, total)
        }
        Text(
            listOf(
                stringResource(Res.string.p1_previous),
                stringResource(Res.string.recovery_reps_count, lastReps),
                p1LoadLabel(lastKg),
            ).joinToString(" • "),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (next != null) {
            Column(
                Modifier.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.large)
                    .padding(Spacing.medium),
                verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
            ) {
                Text(
                    stringResource(Res.string.workout_next_set),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary,
                )
                P1SetTitle(next)
                Text(
                    when {
                        next.isBodyweight -> stringResource(Res.string.label_bodyweight)
                        next.kg == null -> stringResource(Res.string.p1_needs_load)
                        else -> p1LoadLabel(next.kg) + " • " + next.mode.label()
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            val step = stringResource(Res.string.hud_seconds_short, 15)
            val less = stringResource(Res.string.p1_less_rest)
            val more = stringResource(Res.string.p1_more_rest)
            PhoenixButton(
                "−$step", { onAdjust(-15) },
                Modifier.weight(1f).semantics { contentDescription = less },
                enabled = seconds > 0, height = Spacing.huge,
            )
            PhoenixButton(
                "+$step", { onAdjust(15) },
                Modifier.weight(1f).semantics { contentDescription = more },
                enabled = seconds > 0, height = Spacing.huge,
            )
        }
        PhoenixButton(
            stringResource(Res.string.rest_skip), onSkip, Modifier.fillMaxWidth(), enabled = seconds > 0,
            style = PhoenixButtonStyle.Primary, height = Spacing.huge + Spacing.small,
        )
    }
}
