package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.devil.phoenixproject.domain.model.ConnectionState
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.components.PhoenixModalDialogFrame
import com.devil.phoenixproject.presentation.manager.MachineSafetyUiState
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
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

    val selected = remember { (initialRoutine ?: loaded)?.takeIf { it.profileId == profile } }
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
                resultPlan = progress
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

    PhoenixModalDialogFrame(
        title = stringResource(Res.string.p1_trainer_name),
        subtitle = routine?.name,
        onDismiss = onDismiss,
        dismissOnClickOutside = false,
        actions = {
            PhoenixButton(stringResource(Res.string.disconnect), onDismiss, Modifier.weight(1f))
            PhoenixButton(
                stringResource(Res.string.action_stop),
                { send(InnodigymP1Action.Stop) },
                Modifier.weight(1f),
                style = PhoenixButtonStyle.Destructive,
                enabled = state != null,
            )
        },
    ) {
        if (state == null) {
            val error = when (failure) {
                InnodigymP1DiagnosticResult.NotFound -> Res.string.p1_diagnostics_not_found
                InnodigymP1DiagnosticResult.BluetoothUnavailable -> Res.string.p1_diagnostics_bluetooth_unavailable
                null -> Res.string.p1_diagnostics_in_progress
                else -> Res.string.p1_control_failed
            }
            Text(stringResource(error))
            if (failure != null) {
                PhoenixButton(stringResource(Res.string.action_retry), { attempt++ }, Modifier.fillMaxWidth())
            }
            return@PhoenixModalDialogFrame
        }

        val telemetry = state.telemetry
        val liveMode = InnodigymP1Mode.entries.find { it.code == telemetry.modeRaw }
        val loads = telemetry.loadFieldsRaw
        val actual = if (loads[0] == loads[1] && loads[0] % 10 == 0) loads[0] / 10 else null
        if (liveMode != null && actual != null && telemetry.modeRaw == telemetry.secondModeRaw) {
            Text(
                listOf(stringResource(Res.string.cd_trainer_connected), liveMode.label(),
                    "$actual " + stringResource(Res.string.weight_kg_per_cable)).joinToString(" · "),
                style = MaterialTheme.typography.titleSmall,
            )
        } else {
            Text(stringResource(Res.string.p1_control_failed))
        }
        count?.let { reps ->
            val label = when {
                !reps.valid -> stringResource(Res.string.p1_unverified)
                reps.first == reps.second -> stringResource(Res.string.recovery_reps_count, reps.first)
                else -> stringResource(Res.string.p1_counters, reps.first, reps.second)
            }
            val prefix = if (state.mayBeRunning) "" else stringResource(Res.string.p1_previous) + " · "
            Text(prefix + label, style = MaterialTheme.typography.titleMedium)
            if (reps.settling) Text(stringResource(Res.string.p1_wait_reps))
        }
        if (state.mayBeRunning || !state.canConfigure) {
            if (telemetry.phaseOneRaw == 4 && telemetry.phaseTwoRaw == 4) {
                Text(stringResource(Res.string.p1_running))
            }
            Text(stringResource(if (extendedTrial) Res.string.p1_safety_long else Res.string.p1_control_safety))
            return@PhoenixModalDialogFrame
        }
        if (choosing) {
            PhoenixButton(stringResource(Res.string.action_back), { choosing = false }, Modifier.fillMaxWidth())
            PhoenixButton(stringResource(Res.string.p1_free), {
                routine = null
                choosing = false
            }, Modifier.fillMaxWidth())
            for (item in routines) {
                PhoenixButton(item.name, {
                    routine = item
                    choosing = false
                }, Modifier.fillMaxWidth(), enabled = item.exercises.isNotEmpty())
            }
            if (routines.isEmpty()) Text(stringResource(Res.string.empty_no_routines_message))
            return@PhoenixModalDialogFrame
        }
        PhoenixButton(stringResource(Res.string.home_action_routines), { choosing = true },
            Modifier.fillMaxWidth(), enabled = ready)
        if (plan != null) {
            if (set == null) {
                Text(stringResource(if (plan.sets.isEmpty()) Res.string.routine_editor_empty_prompt else Res.string.rest_workout_complete))
                PhoenixButton(stringResource(Res.string.p1_free), { routine = null }, Modifier.fillMaxWidth())
                return@PhoenixModalDialogFrame
            }
            Text(set.exerciseName, style = MaterialTheme.typography.titleMedium)
            val target = when {
                set.durationSeconds != null -> stringResource(Res.string.hud_seconds_short, set.durationSeconds)
                set.reps != null -> stringResource(Res.string.label_reps) + " " + set.reps
                else -> stringResource(Res.string.label_amrap)
            }
            Text(stringResource(Res.string.rest_set_of, set.setNumber, set.setCount) + " · " + target)
            if (set.isWarmup) Text(stringResource(Res.string.hud_warmup_label))
            if (plan.restSeconds > 0) {
                Text(stringResource(Res.string.rest_seconds_remaining, remaining))
                PhoenixButton(stringResource(Res.string.rest_skip), { progress = plan.finishRest() }, Modifier.fillMaxWidth())
                return@PhoenixModalDialogFrame
            }
            Text(stringResource(Res.string.p1_local), style = MaterialTheme.typography.bodySmall)
        }
        if (set?.isBodyweight == true) {
            Text(stringResource(Res.string.label_bodyweight))
        } else {
            P1LoadControls(state, plan, ready, ::send) { mode, kg ->
                if (plan != null) progress = plan.withOverride(mode, kg)
            }
        }
        if (plan != null) {
            PhoenixButton(stringResource(Res.string.p1_mark_set), {
                val elapsed = if (resultPlan === plan && count?.valid == true) {
                    stoppedAt?.elapsedNow()?.inWholeSeconds?.toInt() ?: 0
                } else 0
                progress = plan.completeSet(elapsed)
            },
                Modifier.fillMaxWidth(), enabled = ready)
        }
    }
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

@Composable
private fun P1LoadControls(
    state: InnodigymP1ControlState,
    plan: InnodigymP1Routine?,
    ready: Boolean,
    send: (InnodigymP1Action) -> Unit,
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
    PhoenixButton(mode.label(), {
        val next = InnodigymP1Mode.entries[(mode.ordinal + 1) % InnodigymP1Mode.entries.size]
        select(next, next.allowedKg.first)
    }, Modifier.fillMaxWidth(), enabled = ready)
    val weight = kg
    val range = mode.allowedKg
    if (weight == null) {
        Text(stringResource(Res.string.p1_needs_load))
        PhoenixButton("${range.first} " + stringResource(Res.string.weight_kg_per_cable),
            { select(mode, range.first) }, Modifier.fillMaxWidth(), enabled = ready)
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        PhoenixButton("−", { select(mode, weight - 1) }, enabled = ready && weight > range.first)
        Text("$weight " + stringResource(Res.string.weight_kg_per_cable))
        PhoenixButton("+", { select(mode, weight + 1) }, enabled = ready && weight < range.last)
    }
    val matches = state.matches(mode, weight * 10)
    PhoenixButton(stringResource(Res.string.action_apply), {
        send(InnodigymP1Action.Configure(mode, weight * 10))
    }, Modifier.fillMaxWidth(), enabled = ready && !matches)
    if (mode == InnodigymP1Mode.Standard) {
        var longer by remember(weight, matches) { mutableStateOf(false) }
        if (weight == 2 && matches) {
            PhoenixButton(stringResource(if (longer) Res.string.p1_short else Res.string.p1_long),
                { longer = !longer }, Modifier.fillMaxWidth(), enabled = ready)
        }
        Text(stringResource(if (longer) Res.string.p1_safety_long else Res.string.p1_control_safety),
            style = MaterialTheme.typography.bodySmall)
        PhoenixButton(stringResource(if (longer) Res.string.p1_trial_long else Res.string.p1_trial), {
            send(InnodigymP1Action.StartAt(weight * 10, extended = longer))
        }, Modifier.fillMaxWidth(), style = PhoenixButtonStyle.Primary, enabled = ready && matches && state.canStart)
    } else {
        Text(stringResource(Res.string.p1_setup_only))
    }
}
