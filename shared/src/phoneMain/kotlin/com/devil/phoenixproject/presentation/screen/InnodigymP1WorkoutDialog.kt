package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.devil.phoenixproject.presentation.util.LocalWindowSizeClass
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1DiagnosticResult
import com.devil.phoenixproject.data.ble.InnodigymP1Diagnostics
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Reps
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.domain.model.ConnectionState
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.presentation.components.PhoenixActionShape
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.components.PhoenixSegmentShape
import com.devil.phoenixproject.presentation.components.PhoenixSegmentedControl
import com.devil.phoenixproject.presentation.components.PhoenixStatusDot
import com.devil.phoenixproject.presentation.components.phoenixSegmentFill
import com.devil.phoenixproject.presentation.manager.MachineSafetyUiState
import com.devil.phoenixproject.presentation.util.isCompactAccessibilityLayout
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
import com.devil.phoenixproject.ui.theme.AccessibilityTheme
import com.devil.phoenixproject.ui.theme.Spacing
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.*
import kotlin.time.TimeSource

@Composable
internal fun InnodigymP1WorkoutDialog(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    initialRoutine: Routine? = null,
    useLoadedRoutine: Boolean = true,
) {
    val routines by viewModel.routines.collectAsState()
    val loaded by viewModel.loadedRoutine.collectAsState()
    val profile by viewModel.activeProfileId.collectAsState()
    val originalProfile = remember { profile }
    val connection by viewModel.connectionState.collectAsState()
    val safety by viewModel.machineSafetyUiState.collectAsState()
    val recovering by viewModel.machineSafetyRecoveryInProgress.collectAsState()
    if (profile != originalProfile || safety !is MachineSafetyUiState.Hidden || recovering ||
        (connection !is ConnectionState.Disconnected && connection !is ConnectionState.Error)
    ) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val selected = remember { (initialRoutine ?: loaded.takeIf { useLoadedRoutine })?.takeIf { it.profileId == profile } }
    P1Session(routines.filter { it.profileId == profile }, selected, onDismiss)
}

@Composable
private fun P1Session(routines: List<Routine>, initial: Routine?, onDismiss: () -> Unit) {
    var routine by remember { mutableStateOf(initial) }
    var progress by remember(routine) { mutableStateOf(routine?.let { InnodigymP1Routine.from(it) }) }
    var choosing by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val service: InnodigymP1Diagnostics = koinInject()
    val actions = remember(attempt) { Channel<InnodigymP1Action>(Channel.CONFLATED) }
    var machine by remember(attempt) { mutableStateOf<InnodigymP1ControlState?>(null) }
    var failure by remember(attempt) { mutableStateOf<InnodigymP1DiagnosticResult?>(null) }
    var pending by remember(attempt) { mutableStateOf<InnodigymP1Action?>(null) }
    var count by remember(attempt) { mutableStateOf<InnodigymP1Count?>(null) }
    var stoppedAt by remember(attempt) { mutableStateOf<kotlin.time.TimeMark?>(null) }
    // Capture ownership at the start of a physical effort, including free training.
    // A null routine alone cannot distinguish free training from a cleared result.
    val session by rememberUpdatedState(remember(attempt, routine) { Any() })
    val activePlan by rememberUpdatedState(progress)
    var resultOwner by remember { mutableStateOf<Any?>(null) }
    var resultPlan by remember(attempt) { mutableStateOf<InnodigymP1Routine?>(null) }
    var extendedTrial by remember(attempt) { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, actions) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) onDismiss()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            actions.cancel()
        }
    }
    LaunchedEffect(actions) {
        val tracker = InnodigymP1Reps()
        val result = service.control(actions) { state ->
            if (state.mayBeRunning && machine?.mayBeRunning != true) {
                resultOwner = session
                resultPlan = activePlan
                stoppedAt = null
                extendedTrial = (pending as? InnodigymP1Action.StartAt)?.extended == true
            }
            if (machine?.mayBeRunning == true && state.canConfigure) {
                stoppedAt = TimeSource.Monotonic.markNow()
            }
            count = tracker.update(state)
            machine = state
            val request = pending
            if (request == state.processed ||
                (request is InnodigymP1Action.StartAt && state.mayBeRunning) ||
                (request == InnodigymP1Action.Stop && !state.mayBeRunning && state.processed is InnodigymP1Action.StartAt)
            ) pending = null
        }
        machine = null
        pending = null
        failure = result
    }

    fun send(action: InnodigymP1Action) {
        if (pending != null && action != InnodigymP1Action.Stop) return
        if (actions.trySend(action).isSuccess) pending = action
    }

    val state = machine
    val ready = state?.canConfigure == true && pending == null && count?.settling != true
    val plan = progress
    val set = plan?.current
    var remaining by remember(plan) { mutableIntStateOf(plan?.restSeconds ?: 0) }
    LaunchedEffect(plan) {
        if (plan == null || plan.restSeconds <= 0) return@LaunchedEffect
        val start = TimeSource.Monotonic.markNow()
        while (remaining > 0) {
            delay(250)
            remaining = (plan.restSeconds - start.elapsedNow().inWholeSeconds.toInt()).coerceAtLeast(0)
        }
        progress = plan.finishRest()
    }

    // Once a planned effort stops, offer completion before another start. Editing or
    // repeating is a return to setup only and never sends a trainer command.
    var review by remember(attempt, routine, plan, state?.mayBeRunning) { mutableStateOf(true) }
    val shownCount = count?.takeIf {
        state?.mayBeRunning == true || (
            !choosing && resultOwner === session &&
                (if (plan == null) resultPlan == null else plan.ownsP1Count(resultPlan))
            )
    }
    val reviewing = review && shownCount != null && state?.canConfigure == true &&
        plan != null && set != null && plan.restSeconds == 0 && !choosing
    fun completeSet() {
        if (plan == null || !ready) return
        val elapsed = if (resultPlan === plan && count?.valid == true) {
            stoppedAt?.elapsedNow()?.inWholeSeconds?.toInt() ?: 0
        } else 0
        progress = plan.completeSet(elapsed)
    }
    P1PanelFrame(
        onChoose = if (ready && !choosing && !reviewing && (plan == null || plan.restSeconds == 0) &&
            (routines.isNotEmpty() || routine != null)
        ) ({ choosing = true }) else null,
        page = when {
            choosing -> "picker"
            reviewing -> "review"
            state?.mayBeRunning == true -> "active"
            plan != null && plan.restSeconds > 0 -> "rest"
            else -> "setup"
        },
        routineName = routine?.name,
        stopEnabled = state != null,
        onStop = { send(InnodigymP1Action.Stop) },
        onDismiss = onDismiss,
    ) {
        if (state == null) {
            val error = when (failure) {
                InnodigymP1DiagnosticResult.NotFound -> Res.string.p1_diagnostics_not_found
                InnodigymP1DiagnosticResult.BluetoothUnavailable -> Res.string.p1_diagnostics_bluetooth_unavailable
                null -> Res.string.p1_diagnostics_in_progress
                else -> Res.string.p1_control_failed
            }
            Text(
                stringResource(error),
                style = MaterialTheme.typography.bodyMedium,
                color = if (failure == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )
            if (failure != null) {
                PhoenixButton(stringResource(Res.string.action_retry), { attempt++ }, Modifier.fillMaxWidth(),
                    style = PhoenixButtonStyle.Primary)
            }
            return@P1PanelFrame
        }

        if (set != null && !choosing && plan.restSeconds == 0 && (state.canConfigure || state.mayBeRunning)) {
            P1SetTitle(set)
        }
        val telemetry = state.telemetry
        if (state.mayBeRunning || !state.canConfigure) {
            P1MachineReadout(state)
            shownCount?.let { P1CountReadout(it, state.mayBeRunning) }
            if (telemetry.phaseOneRaw == 4 && telemetry.phaseTwoRaw == 4) {
                Text(
                    stringResource(Res.string.p1_running),
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )
            }
            Text(stringResource(if (extendedTrial) Res.string.p1_safety_long else Res.string.p1_control_safety))
            return@P1PanelFrame
        }
        if (choosing) {
            if (routine != null) Text(
                stringResource(Res.string.p1_local),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (routine != null) {
                PhoenixButton(stringResource(Res.string.p1_free), {
                    routine = null
                    choosing = false
                }, Modifier.fillMaxWidth())
            }
            for (item in routines) {
                PhoenixButton(item.name, {
                    routine = item
                    choosing = false
                }, Modifier.fillMaxWidth(), enabled = item.exercises.isNotEmpty())
            }
            if (routines.isEmpty()) Text(stringResource(Res.string.empty_no_routines_message))
            PhoenixButton(stringResource(Res.string.action_back), { choosing = false }, Modifier.fillMaxWidth())
            return@P1PanelFrame
        }
        if (plan != null && set == null) {
            P1MachineReadout(state)
            Text(stringResource(if (plan.sets.isEmpty()) Res.string.routine_editor_empty_prompt else Res.string.rest_workout_complete))
            PhoenixButton(stringResource(Res.string.p1_free), { routine = null }, Modifier.fillMaxWidth())
            return@P1PanelFrame
        }
        if (plan != null && set != null && plan.restSeconds > 0) {
            P1MachineReadout(state)
            shownCount?.let { P1CountReadout(it, running = false) }
            val total = plan.sets.getOrNull(plan.index - 1)?.restSeconds ?: plan.restSeconds
            P1RestContent(set, remaining, total) { progress = plan.finishRest() }
            return@P1PanelFrame
        }
        if (reviewing && shownCount != null) {
            P1MachineReadout(state)
            P1SetReview(shownCount, ready, { review = false }, ::completeSet)
            return@P1PanelFrame
        }
        shownCount?.let { P1CountReadout(it, running = false) }
        if (set?.isBodyweight == true) {
            P1MachineReadout(state)
            Text(stringResource(Res.string.label_bodyweight))
        } else {
            P1LoadControls(state, plan, ready, ::send, applying = pending is InnodigymP1Action.Configure) { mode, kg ->
                if (plan != null) progress = plan.withOverride(mode, kg)
            }
        }
        if (plan != null) {
            // Bodyweight and manually tracked sets do not require a machine start.
            P1ManualConfirmation(ready, primary = set?.isBodyweight == true, onComplete = ::completeSet)
        }
    }
}

@Composable
internal fun P1SetReview(
    count: InnodigymP1Count,
    ready: Boolean,
    onSetup: () -> Unit,
    onComplete: () -> Unit,
) {
    P1CountReadout(count, running = false, focus = true)
    TextButton(onClick = onSetup, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge)) {
        Text(stringResource(Res.string.p1_back_to_setup))
    }
    P1ManualConfirmation(ready, primary = true, onComplete = onComplete)
}

@Composable
private fun P1ManualConfirmation(ready: Boolean, primary: Boolean, onComplete: () -> Unit) {
    Text(
        stringResource(Res.string.p1_local),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (primary) {
        PhoenixButton(
            stringResource(Res.string.p1_mark_set), onComplete, Modifier.fillMaxWidth(),
            enabled = ready, height = Spacing.huge + Spacing.small,
            style = PhoenixButtonStyle.Primary, icon = Icons.Default.Check,
        )
    } else {
        TextButton(onClick = onComplete, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge)) {
            Text(stringResource(Res.string.p1_mark_set))
        }
    }
}

/** Anchor Stop to the same edge for every phase, even when large type makes the body scroll.
 * Disconnect is the one explicit exit. Outside taps never dismiss a machine session. */
@Composable
internal fun P1PanelFrame(
    routineName: String?,
    stopEnabled: Boolean,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    onChoose: (() -> Unit)? = null,
    page: String = "setup",
    content: @Composable ColumnScope.() -> Unit,
) {
    val window = LocalWindowSizeClass.current
    val colors = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(Spacing.small),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // iOS can offer an unbounded dialog surface. Preserve finite scroll constraints.
            val width = if (constraints.hasBoundedWidth) maxWidth else window.widthDp - Spacing.medium
            val height = if (constraints.hasBoundedHeight) maxHeight else window.heightDp * .88f
            Surface(
                modifier = Modifier.width(minOf(width, 560.dp)).heightIn(max = height),
                color = colors.surfaceContainerLowest,
                contentColor = colors.onSurface,
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.medium, vertical = Spacing.small)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Spacing.huge),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                    ) {
                        Text(
                            routineName ?: stringResource(Res.string.p1_trainer_name),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if (onChoose != null) {
                            IconButton(onClick = onChoose, modifier = Modifier.size(Spacing.huge)) {
                                Icon(
                                    Icons.AutoMirrored.Filled.FormatListBulleted,
                                    stringResource(Res.string.home_action_routines),
                                    tint = colors.primary,
                                )
                            }
                        }
                    }
                    val scroll = rememberScrollState()
                    LaunchedEffect(page) { scroll.scrollTo(0) }
                    Column(
                        modifier = Modifier.weight(1f, fill = false).fillMaxWidth()
                            .verticalScroll(scroll).padding(vertical = Spacing.small),
                        verticalArrangement = Arrangement.spacedBy(Spacing.small),
                        content = content,
                    )
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Max).padding(vertical = Spacing.small),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhoenixButton(
                            stringResource(if (stopEnabled) Res.string.disconnect else Res.string.action_cancel),
                            onDismiss, Modifier.weight(1f), height = Spacing.huge,
                        )
                        if (stopEnabled) {
                            MaterialTheme(colorScheme = colors.copy(primary = colors.error, onPrimary = colors.onError)) {
                                PhoenixButton(
                                    stringResource(Res.string.action_stop),
                                    onStop, Modifier.weight(1f), style = PhoenixButtonStyle.Primary,
                                    height = Spacing.huge + Spacing.small,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A completed set may still be accumulating reports during its own recovery.
 * Advancing to a new set or choosing another routine retires its count. */
internal fun InnodigymP1Routine.ownsP1Count(source: InnodigymP1Routine?): Boolean =
    this === source ||
        (source != null && restSeconds > 0 && sets === source.sets && index == source.index + 1)

/** Only the last symmetric machine report belongs here, never the edited values. */
@Composable
internal fun P1MachineReadout(state: InnodigymP1ControlState) {
    val telemetry = state.telemetry
    val mode = InnodigymP1Mode.entries.find { it.code == telemetry.modeRaw }
    val loads = telemetry.loadFieldsRaw
    if (mode == null || telemetry.secondModeRaw != mode.code || loads[0] != loads[1] || loads[0] % 10 != 0) {
        Text(stringResource(Res.string.p1_control_failed), color = MaterialTheme.colorScheme.error)
        return
    }
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(Spacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PhoenixStatusDot(AccessibilityTheme.colors.connectedGreen)
        Text(
            stringResource(Res.string.p1_reported_load, loads[0] / 10, mode.label()),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun P1CountReadout(reps: InnodigymP1Count, running: Boolean, focus: Boolean = running) {
    val colors = MaterialTheme.colorScheme
    val paired = reps.first == reps.second
    if (focus && reps.valid && paired) {
        val description = stringResource(Res.string.recovery_reps_count, reps.first)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            WorkoutMetric(
                value = reps.first.toString(),
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            Text(
                stringResource(Res.string.label_reps),
                modifier = Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurfaceVariant,
            )
        }
    } else {
        // Do not collapse asymmetric channels to a single, potentially misleading figure.
        val label = when {
            !reps.valid -> stringResource(Res.string.p1_unverified)
            paired -> stringResource(Res.string.recovery_reps_count, reps.first)
            else -> stringResource(Res.string.p1_counters, reps.first, reps.second)
        }
        val prefix = if (running) "" else stringResource(Res.string.p1_previous) + " • "
        Text(
            prefix + label,
            modifier = Modifier.fillMaxWidth(),
            style = if (focus) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleSmall,
            color = when {
                !reps.valid -> colors.error
                !paired -> AccessibilityTheme.colors.warning
                else -> colors.onSurface
            },
            textAlign = if (focus) TextAlign.Center else TextAlign.Start,
        )
    }
    if (reps.settling) Text(
        stringResource(Res.string.p1_wait_reps),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
    )
}

@Composable
private fun P1SetTitle(set: InnodigymP1Set) {
    val target = when {
        set.durationSeconds != null -> stringResource(Res.string.hud_seconds_short, set.durationSeconds)
        set.reps != null -> stringResource(Res.string.label_reps) + " " + set.reps
        else -> stringResource(Res.string.label_amrap)
    }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Text(
            set.exerciseName,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            stringResource(Res.string.rest_set_of, set.setNumber, set.setCount) + " • " + target,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (set.isWarmup) Text(stringResource(Res.string.hud_warmup_label))
    }
}

@Composable
internal fun P1RestContent(next: InnodigymP1Set, remaining: Int, total: Int, onSkip: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(Res.string.rest_seconds_remaining, remaining)
    Column(
        Modifier.fillMaxWidth().padding(bottom = Spacing.small),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(Res.string.p1_rest),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurfaceVariant,
        )
        WorkoutMetric(
            value = formatRestTime(remaining),
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        RestScale(remaining, total)
    }
    Column(
        Modifier.fillMaxWidth()
            .padding(vertical = Spacing.small),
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
                else -> "${next.kg} " + stringResource(Res.string.weight_kg_per_cable) + " • " + next.mode.label()
            },
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface,
        )
    }
    PhoenixButton(stringResource(Res.string.rest_skip), onSkip, Modifier.fillMaxWidth())
}

private fun InnodigymP1ControlState.matches(mode: InnodigymP1Mode, raw: Int): Boolean =
    telemetry.modeRaw == mode.code && telemetry.secondModeRaw == mode.code &&
        telemetry.loadFieldsRaw.take(2) == listOf(raw, raw)

@Composable
private fun InnodigymP1Mode.label() = stringResource(when (this) {
    InnodigymP1Mode.Standard -> Res.string.just_lift_tut_standard
    InnodigymP1Mode.Eccentric -> Res.string.p1_control_eccentric
    InnodigymP1Mode.Chain -> Res.string.p1_control_chain
    InnodigymP1Mode.Speed -> Res.string.p1_control_speed
})

// A single radio group even when translated labels need multiple rows.
@Composable
private fun P1ModePicker(
    selected: InnodigymP1Mode,
    enabled: Boolean,
    onSelect: (InnodigymP1Mode) -> Unit,
) {
    val columns = if (isCompactAccessibilityLayout()) 1 else 2
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val expansionState = stringResource(
        if (expanded) Res.string.external_cd_expanded else Res.string.external_cd_collapsed,
    )
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge)
                .clip(PhoenixActionShape)
                .semantics { stateDescription = expansionState }
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = stringResource(if (expanded) Res.string.cd_collapse else Res.string.cd_expand),
                ) { expanded = !expanded }
                .padding(horizontal = Spacing.small),
            horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(Res.string.summary_stat_mode),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Text(
                selected.label(),
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.End,
            )
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
        }
        if (!expanded) return@Column
        Text(
            stringResource(Res.string.p1_mode_availability),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup()
                .background(colors.surfaceContainerHigh, PhoenixActionShape)
                .padding(Spacing.extraSmall),
            verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
        ) {
            InnodigymP1Mode.entries.chunked(columns).forEach { modes ->
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
                    modes.forEach { option ->
                        val active = option == selected
                        val ink = when {
                            !enabled -> colors.onSurfaceVariant
                            active -> colors.primary
                            else -> colors.onSurface
                        }
                        Row(
                            modifier = Modifier.weight(1f).heightIn(min = Spacing.huge)
                                .clip(PhoenixSegmentShape)
                                .background(phoenixSegmentFill(active))
                                .selectable(
                                    selected = active,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onSelect(option)
                                        expanded = false
                                    },
                                )
                                .padding(Spacing.extraSmall),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.extraSmall, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (active) {
                                Icon(Icons.Default.Check, null, Modifier.size(Spacing.medium), tint = ink)
                            }
                            Text(
                                option.label(),
                                style = MaterialTheme.typography.labelLarge,
                                color = ink,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun P1LoadControls(
    state: InnodigymP1ControlState,
    plan: InnodigymP1Routine?,
    ready: Boolean,
    send: (InnodigymP1Action) -> Unit,
    applying: Boolean = false,
    onOverride: (InnodigymP1Mode, Int) -> Unit,
) {
    val set = plan?.current
    val live = state.telemetry
    val currentMode = InnodigymP1Mode.entries.find { it.code == live.modeRaw }
    var mode by remember(set) { mutableStateOf(set?.mode ?: currentMode ?: InnodigymP1Mode.Standard) }
    var kg by remember(set) {
        val raw = live.loadFieldsRaw.first()
        mutableStateOf(if (set != null) set.kg else (raw / 10).takeIf { raw in mode.observedLoads })
    }
    fun select(next: InnodigymP1Mode, weight: Int) {
        mode = next
        kg = weight
        onOverride(next, weight)
    }
    val weight = kg
    val range = mode.allowedKg
    if (weight == null) {
        P1MachineReadout(state)
        P1ModePicker(mode, ready) { next ->
            if (next != mode) select(next, next.allowedKg.first)
        }
        Text(stringResource(Res.string.p1_needs_load))
        PhoenixButton("${range.first} " + stringResource(Res.string.weight_kg_per_cable),
            { select(mode, range.first) }, Modifier.fillMaxWidth(), enabled = ready)
        return
    }
    val matches = state.matches(mode, weight * 10)
    // When the readings agree, the large number and mode ARE the machine state.
    // Only introduce a second reading when the user needs to compare the two.
    if (!matches || applying) P1MachineReadout(state)
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth()
            .background(colors.surfaceContainer, MaterialTheme.shapes.large)
            .padding(horizontal = Spacing.small, vertical = Spacing.extraSmall),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val status = when {
            applying -> Res.string.p1_awaiting_machine
            matches -> Res.string.p1_matches_machine
            else -> Res.string.p1_load_draft
        }
        val matched = matches && !applying
        Row(
            modifier = Modifier.padding(top = Spacing.small).semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            },
            horizontalArrangement = Arrangement.spacedBy(Spacing.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (matched) Icon(
                Icons.Default.Check, contentDescription = null, modifier = Modifier.size(Spacing.medium),
                tint = AccessibilityTheme.colors.connectedGreen,
            )
            Text(
                stringResource(status),
                style = MaterialTheme.typography.labelLarge,
                color = if (matched) colors.onSurface else colors.primary,
                textAlign = TextAlign.Center,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (range.first != range.last) {
                FilledTonalIconButton(
                    onClick = { select(mode, weight - 1) },
                    modifier = Modifier.size(Spacing.huge + Spacing.small),
                    enabled = ready && weight > range.first,
                ) {
                    Icon(Icons.Default.Remove, contentDescription = stringResource(Res.string.cd_decrease_weight))
                }
            }
            Column(
                modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WorkoutMetric(weight.toString(), style = MaterialTheme.typography.displayLarge)
                Text(
                    stringResource(Res.string.weight_kg_per_cable),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            if (range.first != range.last) {
                FilledTonalIconButton(
                    onClick = { select(mode, weight + 1) },
                    modifier = Modifier.size(Spacing.huge + Spacing.small),
                    enabled = ready && weight < range.last,
                ) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(Res.string.cd_increase_weight))
                }
            }
        }
        P1ModePicker(mode, ready) { next ->
            if (next != mode) select(next, next.allowedKg.first)
        }
    }
    // Apply and Start must never replace each other under the thumb. Keep the
    // physical-stop reminder between their positions, even at the minimum load.
    if (!matches) {
        PhoenixButton(
            label = stringResource(Res.string.action_apply),
            onClick = { send(InnodigymP1Action.Configure(mode, weight * 10)) },
            modifier = Modifier.fillMaxWidth(),
            style = PhoenixButtonStyle.Primary,
            height = Spacing.huge + Spacing.small,
            enabled = ready && !matches,
            loading = applying,
        )
    }
    if (mode == InnodigymP1Mode.Standard) {
        var longer by remember(weight, matches) { mutableStateOf(false) }
        if (weight == 2 && matches) {
            PhoenixSegmentedControl(
                options = listOf(false, true),
                selected = longer,
                onSelect = { longer = it },
                label = { stringResource(Res.string.hud_seconds_short, if (it) 15 else 10) },
                enabled = ready,
            )
        }
        Text(stringResource(if (longer) Res.string.p1_safety_long else Res.string.p1_control_safety),
            style = MaterialTheme.typography.bodyMedium)
        if (matches && !applying) {
            PhoenixButton(
                stringResource(if (longer) Res.string.p1_trial_long else Res.string.p1_trial),
                { send(InnodigymP1Action.StartAt(weight * 10, extended = longer)) },
                Modifier.fillMaxWidth(),
                style = PhoenixButtonStyle.Primary,
                icon = Icons.Default.PlayArrow,
                height = Spacing.huge + Spacing.small,
                enabled = ready && matches && state.canStart,
            )
        }
    } else {
        Text(stringResource(Res.string.p1_setup_only))
    }
}
