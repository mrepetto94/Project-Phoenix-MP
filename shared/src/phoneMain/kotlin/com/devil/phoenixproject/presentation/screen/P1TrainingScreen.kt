package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.devil.phoenixproject.data.ble.P1_SET_LIMIT_SECONDS
import com.devil.phoenixproject.presentation.components.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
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
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.data.ble.InnodigymP1Set
import com.devil.phoenixproject.domain.model.ConnectionState
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.presentation.components.PhoenixActionShape
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.components.PhoenixSegmentShape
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

@Composable
internal fun P1RemoteTrainingScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    initialRoutine: Routine? = null,
    sessionAllowed: Boolean = true,
) {
    val routines by viewModel.routines.collectAsState()
    val profile by viewModel.activeProfileId.collectAsState()
    val originalProfile = remember { profile }
    val connection by viewModel.connectionState.collectAsState()
    val safety by viewModel.machineSafetyUiState.collectAsState()
    val recovering by viewModel.machineSafetyRecoveryInProgress.collectAsState()
    val conflict = !sessionAllowed || profile != originalProfile || !viewModel.isRoutineResumeProfileCurrent(profile) ||
        (initialRoutine != null && initialRoutine.profileId != profile) ||
        safety !is MachineSafetyUiState.Hidden || recovering ||
        (connection !is ConnectionState.Disconnected && connection !is ConnectionState.Error)
    val workout = remember {
        P1WorkoutState(initialRoutine, viewModel.workoutParameters.value.justLiftRestSeconds.takeIf { it > 0 } ?: 60)
    }
    if (workout.releaseUnconfirmed || conflict) {
        // Leaving the effect below cancels the transport. Keep its emergency
        // warning above the underlying route even if the conflict clears.
        if (workout.releaseUnconfirmed || workout.active) {
            P1ReleaseWarning(onDismiss)
        } else {
            LaunchedEffect(Unit) { onDismiss() }
        }
        return
    }
    val freeName = stringResource(Res.string.p1_free)
    val log = remember(viewModel, profile, workout.routine?.id) { P1SetLog(viewModel, profile, freeName) }
    val service: InnodigymP1Diagnostics = koinInject()
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    val actions = remember(attempt) { Channel<InnodigymP1Action>(Channel.CONFLATED) }
    var failure by remember(attempt) { mutableStateOf<InnodigymP1DiagnosticResult?>(null) }
    var interrupted by remember(attempt) { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current

    DisposableEffect(owner, actions) {
        var accepting = true
        fun terminate(result: InnodigymP1DiagnosticResult? = null) {
            if (!accepting) return
            accepting = false
            workout.disconnect()
            failure = result
            interrupted = result == null
            actions.cancel()
        }
        val link = scope.launch {
            val result = service.control(
                actions,
                onState = { if (accepting) workout.observe(it) },
                onLinkFailure = { terminate(InnodigymP1DiagnosticResult.ReadFailed) },
            )
            terminate(result)
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                terminate()
                link.cancel()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            terminate()
            link.cancel()
        }
    }

    fun send(action: InnodigymP1Action) {
        if (!interrupted && failure == null) workout.issue(action) { actions.trySend(it).isSuccess }
    }
    fun save(reps: Int) {
        val draft = workout.prepareSave(reps) ?: return
        val submitted = log.submit(draft)
        scope.launch { workout.finishSave(draft, submitted.await().isSuccess) }
    }

    val state = workout.machine
    val review = workout.review
    val recovery = workout.recovery
    val plan = workout.plan
    val set = plan?.current
    val ready = workout.ready
    val starting = workout.active
    val linked = state != null && !interrupted && failure == null
    val selectable = !starting && ready && !workout.checking && !choosing &&
        review == null && recovery == null && (workout.routine != null || routines.any { it.profileId == profile })
    val page = when {
        starting -> "active"
        review != null -> "review"
        recovery != null -> "rest"
        !linked -> "connection"
        choosing -> "picker"
        workout.checking -> "check"
        else -> "setup"
    }
    val timer = workout.timerStart
    var remaining by remember(timer, recovery) { mutableIntStateOf(recovery?.left() ?: workout.limit) }
    LaunchedEffect(timer, recovery) {
        if (recovery != null) {
            while (recovery.left() > 0) {
                remaining = recovery.left()
                delay(200)
            }
            workout.finishRest(recovery)
        } else if (timer != null) {
            do {
                remaining = (workout.limit - timer.elapsedNow().inWholeSeconds.toInt()).coerceAtLeast(0)
                delay(200)
            } while (remaining > 0)
        }
    }

    P1PanelFrame(
        routineName = workout.routine?.name,
        stopEnabled = starting,
        onStop = { send(InnodigymP1Action.Stop) },
        onDismiss = onDismiss,
        onChoose = if (selectable) ({ choosing = true }) else null,
        page = page,
        linked = linked,
        allowDismiss = !workout.saving && (review == null || workout.pendingDraft != null),
    ) {
        if (starting && state != null) {
            if (workout.checking) {
                Text(stringResource(Res.string.p1_check_title), style = MaterialTheme.typography.headlineSmall)
            } else if (set != null) P1SetTitle(set)
            P1ActiveSet(state, workout.count, remaining.takeIf { timer != null },
                stopping = workout.pending == InnodigymP1Action.Stop)
            return@P1PanelFrame
        }
        // A finished, confirmed set can be saved offline. Never accept an unconfirmed stop.
        if (review != null) {
            if (set != null) P1SetTitle(set)
            val draft = workout.pendingDraft
            key(review) {
                P1ReviewSet(
                    count = workout.count.takeIf { review.measured },
                    kg = review.kg,
                    ready = !review.measured || workout.count?.settling != true,
                    saving = workout.saving,
                    onSave = ::save,
                    onSetup = workout::discardReview,
                    saveError = if (!workout.saving && draft != null) stringResource(Res.string.p1_save_failed) else null,
                    onRetry = draft?.let { submitted -> { save(submitted.reps) } },
                    pendingReps = draft?.reps,
                )
            }
            return@P1PanelFrame
        }
        if (recovery != null) {
            P1Recovery(
                remaining, recovery.total, recovery.last.reps, recovery.last.kgPerCable, set,
                onAdjust = workout::adjustRest, onSkip = { workout.finishRest(recovery) },
            )
            return@P1PanelFrame
        }
        if (state == null || !linked) {
            val loading = failure == null && !interrupted
            val message = when {
                loading -> Res.string.p1_diagnostics_in_progress
                !interrupted && failure == InnodigymP1DiagnosticResult.NotFound -> Res.string.p1_diagnostics_not_found
                !interrupted && failure == InnodigymP1DiagnosticResult.BluetoothUnavailable -> Res.string.p1_diagnostics_bluetooth_unavailable
                else -> Res.string.p1_control_failed
            }
            Text(stringResource(message), style = MaterialTheme.typography.titleMedium,
                color = if (loading) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
            if (!loading) PhoenixButton(stringResource(Res.string.action_retry), { attempt++ },
                Modifier.fillMaxWidth(), style = PhoenixButtonStyle.Primary)
            return@P1PanelFrame
        }
        if (choosing) {
            if (workout.routine != null) {
                PhoenixButton(freeName, { workout.choose(null); choosing = false }, Modifier.fillMaxWidth())
            }
            for (item in routines.filter { it.profileId == profile }) {
                PhoenixButton(item.name, { workout.choose(item); choosing = false }, Modifier.fillMaxWidth(),
                    enabled = item.exercises.isNotEmpty())
            }
            PhoenixButton(stringResource(Res.string.action_back), { choosing = false }, Modifier.fillMaxWidth())
            return@P1PanelFrame
        }
        if (workout.checking) {
            P1StopCheck(workout, send = ::send)
            return@P1PanelFrame
        }
        if (plan != null && set == null) {
            Text(stringResource(if (plan.sets.isEmpty()) Res.string.routine_editor_empty_prompt else Res.string.rest_workout_complete),
                style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(Res.string.p1_saved_sets, workout.saved))
            PhoenixButton(freeName, { workout.choose(null) }, Modifier.fillMaxWidth())
            return@P1PanelFrame
        }
        if (set != null) P1SetTitle(set) else {
            Text(freeName, style = MaterialTheme.typography.headlineMedium)
            if (workout.saved > 0) Text(stringResource(Res.string.p1_saved_sets, workout.saved),
                style = MaterialTheme.typography.titleMedium)
        }
        if (set?.isBodyweight == true) {
            Text(stringResource(Res.string.label_bodyweight))
            PhoenixButton(stringResource(Res.string.p1_log_manual), workout::manualReview,
                Modifier.fillMaxWidth(), enabled = ready, style = PhoenixButtonStyle.Primary)
        } else {
            P1LoadControls(
                state, plan, ready, ::send,
                applying = workout.pending is InnodigymP1Action.Configure,
                preferredKg = workout.preferredKg, verified = workout.physicalReady,
                onCheck = workout::checkStop, onManual = workout::manualReview,
                onOverride = workout::setLoad,
            )
        }
    }
}

/** Root-level workout surface. No scrim, draggable sheet or competing navigation.
 * Stop is outside the scroll container and replaces the exit only while a load may be active. */
@Composable
internal fun P1PanelFrame(
    routineName: String?,
    stopEnabled: Boolean,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    onChoose: (() -> Unit)? = null,
    page: String = "setup",
    chooseLabel: String? = null,
    linked: Boolean = true,
    allowDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BackHandler { if (!stopEnabled && allowDismiss) onDismiss() }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainerLowest, contentColor = colors.onSurface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                .padding(horizontal = Spacing.medium),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = Spacing.huge),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            ) {
                if (linked) PhoenixStatusDot(AccessibilityTheme.colors.connectedGreen)
                Text(
                    routineName ?: stringResource(Res.string.p1_trainer_name),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (!stopEnabled && onChoose != null) {
                    IconButton(onClick = onChoose, modifier = Modifier.size(Spacing.huge)) {
                        Icon(Icons.AutoMirrored.Filled.FormatListBulleted,
                            chooseLabel ?: stringResource(Res.string.home_action_routines), tint = colors.primary)
                    }
                }
                if (!stopEnabled && allowDismiss) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = Spacing.huge)) {
                        Text(stringResource(if (linked) Res.string.disconnect else Res.string.action_close))
                    }
                }
            }
            key(page) {
                Column(
                    Modifier.widthIn(max = 560.dp).fillMaxWidth().weight(1f)
                        .verticalScroll(rememberScrollState()).padding(vertical = Spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.large, Alignment.CenterVertically),
                    content = content,
                )
            }
            if (stopEnabled) {
                MaterialTheme(colorScheme = colors.copy(primary = colors.error, onPrimary = colors.onError)) {
                    PhoenixButton(
                        stringResource(Res.string.action_stop), onStop,
                        Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(vertical = Spacing.small),
                        style = PhoenixButtonStyle.Primary, height = 64.dp,
                    )
                }
            }
        }
    }
}

/** One short, explicitly initiated check on this connection. A timeout never unlocks longer sets. */
@Composable
internal fun P1ReleaseWarning(onClose: () -> Unit) {
    P1PanelFrame(
        routineName = null, stopEnabled = false, onStop = {}, onDismiss = {},
        linked = false, allowDismiss = false, page = "unconfirmed",
    ) {
        Text(
            stringResource(Res.string.p1_release_unconfirmed),
            style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
        Text(stringResource(Res.string.p1_control_failed), style = MaterialTheme.typography.titleMedium)
        PhoenixButton(stringResource(Res.string.p1_checked_idle), onClose,
            Modifier.fillMaxWidth(), style = PhoenixButtonStyle.Primary)
    }
}

@Composable
internal fun P1StopCheck(
    workout: P1WorkoutState, onCancel: () -> Unit = workout::cancelCheck, send: (InnodigymP1Action) -> Unit,
) {
    val state = workout.machine ?: return
    val ready = workout.ready
    val matched = state.matches(InnodigymP1Mode.Standard, 20)
    val colors = MaterialTheme.colorScheme
    Text(stringResource(Res.string.p1_check_title), style = MaterialTheme.typography.headlineMedium)
    Text(stringResource(Res.string.p1_check_info), style = MaterialTheme.typography.bodyLarge)
    if (workout.checkFailed) Text(stringResource(Res.string.p1_check_failed), color = colors.error)
    if (!matched) {
        P1MachineReadout(state)
        PhoenixButton(stringResource(Res.string.p1_prepare_check),
            { send(InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 20)) },
            Modifier.fillMaxWidth(), enabled = ready, loading = workout.pending is InnodigymP1Action.Configure,
            style = PhoenixButtonStyle.Primary)
    } else {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Spacing.huge)
                .toggleable(workout.physicalReady, enabled = ready, role = Role.Checkbox) { workout.physicalReady = it },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = workout.physicalReady, onCheckedChange = null, enabled = ready)
            Text(stringResource(Res.string.p1_physical_ready), modifier = Modifier.padding(Spacing.small))
        }
        Text(stringResource(Res.string.p1_stop_warning), style = MaterialTheme.typography.bodyMedium)
        PhoenixButton(stringResource(Res.string.p1_check_trial), { send(InnodigymP1Action.StartAt(20)) },
            Modifier.fillMaxWidth(), enabled = ready && workout.physicalReady,
            style = PhoenixButtonStyle.Primary, height = 58.dp)
    }
    TextButton(onClick = onCancel, enabled = workout.pending == null, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(Res.string.action_back))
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
internal fun P1SetTitle(set: InnodigymP1Set) {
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
internal fun InnodigymP1Mode.label() = stringResource(when (this) {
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
    preferredKg: Int? = null,
    verified: Boolean = false,
    onCheck: (Int) -> Unit = {},
    onManual: (() -> Unit)? = null,
    onOverride: (InnodigymP1Mode, Int) -> Unit,
) {
    val set = plan?.current
    val live = state.telemetry
    val currentMode = InnodigymP1Mode.entries.find { it.code == live.modeRaw }
    var mode by remember(set) { mutableStateOf(set?.mode ?: currentMode ?: InnodigymP1Mode.Standard) }
    var kg by remember(set) {
        val raw = live.loadFieldsRaw.first()
        mutableStateOf(if (set != null) set.kg else
            preferredKg?.takeIf { mode == InnodigymP1Mode.Standard && mode.supportsKg(it) }
                ?: (raw / 10).takeIf { raw in mode.observedLoads })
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
        if (state.manualTwentyKg && onManual != null && !applying) {
            PhoenixButton(stringResource(Res.string.p1_log_manual), onManual, Modifier.fillMaxWidth(),
                enabled = ready, style = PhoenixButtonStyle.Primary)
        }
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
        if (applying || !matches) {
            Text(
                stringResource(if (applying) Res.string.p1_awaiting_machine else Res.string.p1_load_draft),
                style = MaterialTheme.typography.labelLarge, color = colors.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
                WorkoutMetric(weight.toString())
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
    // Never make the second tap of an Apply gesture start the machine.
    var settling by remember { mutableStateOf(false) }
    LaunchedEffect(applying) {
        if (applying) settling = true else if (settling) {
            delay(650)
            settling = false
        }
    }
    if (!matches || applying) {
        PhoenixButton(
            label = stringResource(Res.string.action_apply),
            onClick = { send(InnodigymP1Action.Configure(mode, weight * 10)) },
            modifier = Modifier.fillMaxWidth(),
            style = PhoenixButtonStyle.Primary,
            height = 58.dp, enabled = ready && !matches && !applying, loading = applying,
        )
    }
    if (mode != InnodigymP1Mode.Standard) {
        Text(stringResource(Res.string.p1_setup_only))
    } else if (matches && !applying) {
        val armed = state.canStartSet && verified
        if (armed) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Check, contentDescription = null,
                    tint = AccessibilityTheme.colors.connectedGreen, modifier = Modifier.size(Spacing.medium))
                Text(stringResource(Res.string.p1_verified), style = MaterialTheme.typography.labelLarge)
            }
            Text(
                stringResource(Res.string.p1_full_limit, P1_SET_LIMIT_SECONDS / 60) + "\n" +
                    stringResource(Res.string.p1_stop_warning),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                color = colors.onSurfaceVariant,
            )
        }
        PhoenixButton(
            label = stringResource(if (armed) Res.string.p1_start_set else Res.string.p1_check_title),
            onClick = {
                if (armed) send(InnodigymP1Action.StartSet(weight * 10, physicalStopVerified = verified))
                else onCheck(weight)
            },
            modifier = Modifier.fillMaxWidth(), style = PhoenixButtonStyle.Primary,
            icon = if (armed) Icons.Default.PlayArrow else null, height = 60.dp,
            enabled = ready && state.canStart && !settling,
        )
    }
    if (onManual != null && (matches || state.manualTwentyKg) && !applying) {
        TextButton(onClick = onManual, enabled = ready, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.huge)) {
            Text(stringResource(Res.string.p1_log_manual))
        }
    }
}
