package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.presentation.components.PhoenixMutedText
import com.devil.phoenixproject.ui.theme.Spacing
import org.jetbrains.compose.resources.stringResource
import projectphoenix.shared.generated.resources.Res
import projectphoenix.shared.generated.resources.hud_seconds_short
import projectphoenix.shared.generated.resources.hud_warmup_label
import projectphoenix.shared.generated.resources.label_amrap
import projectphoenix.shared.generated.resources.label_bodyweight
import projectphoenix.shared.generated.resources.p1_needs_load
import projectphoenix.shared.generated.resources.recovery_reps_count
import projectphoenix.shared.generated.resources.set_ready_set_numbered
import projectphoenix.shared.generated.resources.superset_rest_short
import projectphoenix.shared.generated.resources.template_preview_sets_reps
import projectphoenix.shared.generated.resources.weight_kg_per_cable

/** Keep the actual order, including interleaved supersets and warmups. */
internal fun previewSetRuns(sets: List<InnodigymP1Set>): List<IntRange> = buildList {
    var start = 0
    while (start < sets.size) {
        var end = start
        while (end < sets.lastIndex) {
            val previous = sets[end]
            if (sets[end + 1] != previous.copy(setNumber = previous.setNumber + 1)) break
            end++
        }
        add(start..end)
        start = end + 1
    }
}

/** Read-only prescription. No BLE session or view model is created here. */
@Composable
internal fun P1RoutinePreview(plan: InnodigymP1Routine) {
    val runs = remember(plan) { previewSetRuns(plan.sets) }
    var exerciseNumber = 0
    for (run in runs) {
        val set = plan.sets[run.first]
        val target = when {
            set.durationSeconds != null -> stringResource(Res.string.hud_seconds_short, set.durationSeconds)
            set.reps != null -> stringResource(Res.string.recovery_reps_count, set.reps)
            else -> stringResource(Res.string.label_amrap)
        }
        val prescription = when {
            run.first != run.last -> stringResource(Res.string.template_preview_sets_reps, run.count(), target)
            set.setCount > 1 -> stringResource(Res.string.set_ready_set_numbered, set.setNumber) + " • " + target
            else -> target
        }
        val load = when {
            set.isBodyweight -> stringResource(Res.string.label_bodyweight)
            set.kg != null -> "${set.kg} " + stringResource(Res.string.weight_kg_per_cable)
            else -> null
        }
        val rest = if (set.restSeconds > 0 && run.first < plan.sets.lastIndex) {
            stringResource(Res.string.superset_rest_short, set.restSeconds)
        } else null
        // Only uninterrupted runs belong together. A superset can revisit an exercise
        // later, and each occurrence must stay at its actual position in the plan.
        val previous = plan.sets.getOrNull(run.first - 1)
        val startsExercise = previous == null || previous.exerciseName != set.exerciseName ||
            (!previous.isWarmup && set.setNumber <= previous.setNumber)
        if (startsExercise) exerciseNumber++
        Row(
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
                .padding(horizontal = Spacing.medium, vertical = Spacing.small),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
        ) {
            Box(
                modifier = Modifier.sizeIn(minWidth = Spacing.extraLarge),
                contentAlignment = Alignment.Center,
            ) {
                if (startsExercise) {
                    Text(
                        text = exerciseNumber.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = .10f), CircleShape)
                            .padding(horizontal = Spacing.small, vertical = Spacing.extraSmall),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
            ) {
                if (startsExercise) Text(set.exerciseName, style = MaterialTheme.typography.titleMedium)
                if (set.isWarmup) PhoenixMutedText(stringResource(Res.string.hud_warmup_label))
                Text(
                    text = listOfNotNull(prescription, load, rest).joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (load == null) PhoenixMutedText(stringResource(Res.string.p1_needs_load))
            }
        }
    }
}
