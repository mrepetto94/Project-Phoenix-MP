package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.ConnectionState
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.domain.model.elapsedRealtimeMillis
import com.devil.phoenixproject.presentation.manager.MachineSafetyUiState
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
import com.russhwolf.settings.Settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.datetime.*
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit
import kotlin.time.Clock
import kotlin.time.TimeSource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.*

// Keep the age of telemetry and intent grants advancing during screen lock.
private object WristClock : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
    override fun read(): Long = elapsedRealtimeMillis()
}

/** Default path has no command channel. Entering the separate remote closes the
 * observer first, then the remote establishes its own verified connection. */
@Composable
internal fun P1TrainingScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    initialRoutine: Routine? = null,
    sessionAllowed: Boolean = true,
) {
    var remote by remember { mutableStateOf(false) }
    if (remote) {
        P1RemoteTrainingScreen(viewModel, onDismiss, initialRoutine, sessionAllowed)
        return
    }
    val profile by viewModel.activeProfileId.collectAsState()
    val originalProfile = remember { profile }
    val connection by viewModel.connectionState.collectAsState()
    val safety by viewModel.machineSafetyUiState.collectAsState()
    val recovering by viewModel.machineSafetyRecoveryInProgress.collectAsState()
    if (!sessionAllowed || profile != originalProfile || !viewModel.isRoutineResumeProfileCurrent(profile) ||
        (initialRoutine != null && initialRoutine.profileId != profile) ||
        safety !is MachineSafetyUiState.Hidden || recovering ||
        (connection !is ConnectionState.Disconnected && connection !is ConnectionState.Error)) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val prefs: Settings = koinInject()
    val service: InnodigymP1Diagnostics = koinInject()
    val routines by viewModel.routines.collectAsState()
    val today = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date.toString() }
    val free = stringResource(Res.string.p1_day_blank)
    val coach = remember {
        P1Coach(prefs, originalProfile, today) { viewModel.isRoutineResumeProfileCurrent(originalProfile) }
    }
    val rest = remember { viewModel.workoutParameters.value.justLiftRestSeconds.takeIf { it > 0 } ?: 90 }
    val log = remember { P1SetLog(viewModel, originalProfile, free) }
    val state = remember {
        val last = coach.latest()?.takeIf { it.date == today }
        val cached = coach.cachedPlan()?.takeUnless { last?.complete == true && last.planId == it.id }
        P1DailyState(P1Turn(today, free, rest, initialRoutine, cached, last), P1Turn(today, free, rest))
    }
    val wrist = remember(state) { P1Wrist(state, WristClock) }
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<P1Sync?>(null) }
    var followCoach by remember { mutableStateOf(initialRoutine == null) }
    var epoch by remember { mutableIntStateOf(0) }
    val activityKey = "p1.activity.$originalProfile"
    val firstProfile = remember {
        prefs.getStringOrNull("p1.activity.primary") ?: originalProfile.also {
            prefs.putString("p1.activity.primary", it)
        }
    }
    var watch by remember { mutableStateOf(prefs.getBoolean(activityKey, coach.available && firstProfile == originalProfile)) }
    var syncRevision by remember { mutableIntStateOf(0) }
    fun sync(enroll: Boolean) {
        if (syncing) return
        syncing = true
        scope.launch {
            try {
                result = coach.sync(enroll)
                if (result == P1Sync.Ok && followCoach && !wrist.enabled && state.owner.index == 0 &&
                    state.active == null && state.review == null && !state.guestTurn && !state.uncertain) {
                    val previous = coach.latest()
                    val plan = coach.cachedPlan()?.takeUnless { previous?.complete == true && previous.planId == it.id }
                    state.owner = P1Turn(today, free, rest, plan = plan, previous = previous)
                }
            } finally {
                syncing = false
            }
        }
    }
    LaunchedEffect(syncRevision) {
        if (coach.paired) {
            snapshotFlow { syncing }.first { !it }
            sync(false)
        }
    }

    fun save(rir: String) {
        if (!state.safe || state.saving || !viewModel.isRoutineResumeProfileCurrent(originalProfile)) return
        val draft = state.pending ?: state.draft(rir, free) ?: return
        val turn = state.turn
        val entry = draft.observed ?: return
        val guest = state.guestTurn
        state.saving = true
        viewModel.viewModelScope.launch {
            try {
                if (!guest) {
                    log.submit(draft).await().getOrThrow()
                    coach.record(turn.log.copy(sets = turn.log.sets + entry))
                }
                turn.append(entry)
                state.review = null
                state.pending = null
                if (!guest) syncRevision++
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Keep the original session and set ids for a retry.
            } finally {
                state.saving = false
            }
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, epoch, state.manual) {
        var link: Job? = null
        fun reset() {
            if (wrist.enabled) wrist.close() else wrist.invalidate()
            state.disconnected()
        }
        fun open() {
            if (state.manual || state.uncertain || state.failure != null || link != null) return
            val tracker = InnodigymP1Observer()
            val clock = TimeSource.Monotonic.markNow()
            link = scope.launch(Dispatchers.Main) {
                fun foreground() = isActive && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    viewModel.isRoutineResumeProfileCurrent(originalProfile) && !state.manual &&
                    !state.uncertain && state.failure == null
                fun mayRetry() = foreground() && !wrist.enabled && !wrist.inFlight &&
                    !state.saving && state.pending == null && state.review == null &&
                    state.active == null && (!state.linked || state.idle)
                fun frame(measurement: InnodigymP1Parser.WorkoutTelemetry) {
                    if (isActive && state.failure == null) {
                        tracker.sample(measurement, clock.elapsedNow().inWholeMilliseconds)
                        // One verified idle frame on a new link is not an
                        // interrupted set. Wait for the observer's baseline.
                        if (!state.linked && !tracker.idle &&
                            InnodigymP1ControlState(measurement, false).canConfigure) return
                        state.reading(tracker, currentTimeMillis())?.let { save(it) }
                    }
                }
                val response = service.observeSets(
                    onSample = { sample ->
                        frame(sample)
                        // Physical activity, a handoff or a screen change
                        // between the opt-in tap and the poll revokes it.
                        if (wrist.enabled && (!foreground() || !watch || !state.changeable ||
                                state.guestTurn || state.guestName.isNotEmpty() || state.turn.finished ||
                                state.turn.next?.bodyweight == true)) wrist.close()
                    },
                    onFailure = {
                        if (isActive) {
                            tracker.reset()
                            reset()
                        }
                    },
                    controlIfReady = {
                        if (wrist.enabled && foreground() && state.changeable && watch) {
                            tracker.reset() // The phone trial is never a training set.
                            wrist.begin { watch && viewModel.isRoutineResumeProfileCurrent(originalProfile) }
                        } else null
                    },
                    requiresContinuousTelemetry = { wrist.retained },
                    onControlState = { sample ->
                        check(!wrist.retained || (watch && wrist.backgroundEligible))
                        if (isActive && state.failure == null && wrist.observe(sample)) frame(sample.telemetry)
                    },
                    canReconnect = ::mayRetry,
                )
                if (isActive) {
                    reset()
                    state.failure = response
                }
            }
        }
        fun close() {
            link?.cancel()
            link = null
            reset()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    // Only an already verified native session can remain open.
                    if (!watch || link?.isActive != true || !wrist.pauseForWatch()) close()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (!wrist.resumeOnPhone()) close()
                    open()
                }
                Lifecycle.Event.ON_DESTROY -> close()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) open()
        onDispose {
            lifecycle.removeObserver(observer)
            close()
        }
    }

    val owner = state.owner
    val next = owner.next
    val wristExercise = next?.exercise ?: free
    val wristTarget = listOfNotNull(
        owner.day?.let { "${(owner.index + 1).coerceAtMost(it.sets.size)}/${it.sets.size}" },
        next?.kg?.let { "$it " + stringResource(Res.string.weight_kg_per_cable) },
        next?.reps?.let { "× $it" }, next?.rir?.let { "RIR $it" },
    ).joinToString(" · ")
    val labels = P1WristLabels(wristExercise, wristTarget, stringResource(Res.string.p1_watch_hint),
        stringResource(Res.string.p1_check_title), stringResource(Res.string.p1_stop_warning))
    BindP1Wrist(wrist, watch, labels, { viewModel.isRoutineResumeProfileCurrent(originalProfile) }, ::save)
    DisposableEffect(Unit) { onDispose { endP1LiveActivity() } }
    LaunchedEffect(watch, owner, owner.index, owner.until, wristExercise, wristTarget, state.uncertain) {
        if (watch && !state.uncertain && !owner.finished)
            updateP1LiveActivity(wristExercise, wristTarget, owner.until)
        else endP1LiveActivity()
    }
    fun changeControl() {
        if (wrist.inFlight || state.uncertain) return
        if (wrist.enabled) {
            wrist.close()
            state.menu = false
        } else {
            if (!watch || !viewModel.isRoutineResumeProfileCurrent(originalProfile)) return
            wrist.enable()
            if (!wrist.enabled) return
        }
        // The existing poll loop notices the opt-in. Closing the lease returns
        // to observation on that same subscription; neither path reconnects.
    }
    if (wrist.preflight && !state.uncertain) {
        P1WatchCheck(wrist, ::changeControl)
        return
    }
    val control = wrist.takeIf { watch && it.status.isNotEmpty() }
    P1DailyPanel(state, onDismiss, wrist = control, onControl = ::changeControl, onRetry = {
        state.failure = null
        state.manual = false
        epoch++
    }, onSave = ::save, onFinish = {
        if (!wrist.inFlight && state.changeable && !state.guestTurn && owner.index > 0) {
            coach.record(owner.log.copy(complete = true))
            if (coach.paired) viewModel.viewModelScope.launch { coach.sync() }
            onDismiss()
        }
    }) {
        P1DailyOptions(
            state, coach, result, syncing, ::sync, watch, {
                watch = it
                prefs.putBoolean(activityKey, it)
            }, routines.filter { it.profileId == originalProfile }, { routine, day ->
                if (state.changeable && owner.index == 0 && !state.guestTurn) {
                    followCoach = false
                    state.owner = P1Turn(today, free, rest, routine, day, coach.latest())
                    state.menu = false
                }
            }, { if (state.changeable && !state.guestTurn) remote = true },
            wrist, ::changeControl,
        )
    }
}

@Composable
private fun BindP1Wrist(
    wrist: P1Wrist, watch: Boolean, labels: P1WristLabels,
    owner: () -> Boolean, save: (String) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestLabels by rememberUpdatedState(labels)
    val latestWatch by rememberUpdatedState(watch)
    val latestSave by rememberUpdatedState(save)
    val latestOwner by rememberUpdatedState(owner)
    fun live() = latestWatch && !wrist.day.guestTurn && latestOwner() &&
        (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            wrist.retained && wrist.backgroundEligible)
    val offline = remember { mapOf("phase" to "offline") }
    fun publish() {
        val data = when {
            live() -> wrist.snapshot(latestLabels)
            wrist.stopAvailable && !wrist.day.guestTurn && latestOwner() ->
                wrist.snapshot(latestLabels).filterKeys { it in setOf("phase", "token", "canStop") }
            else -> offline
        }
        publishP1Wrist(data)
    }
    DisposableEffect(wrist, lifecycle) {
        val remove = observeP1Wrist({ command ->
            val accepted = (command["action"] == "stop" || live()) && wrist.receive(command, latestSave)
            if (accepted) publish()
            accepted
        }, { wrist.status = it }, ::publish)
        onDispose {
            remove()
            publishP1Wrist(offline)
        }
    }
    LaunchedEffect(wrist, lifecycle, watch, wrist.status.isNotEmpty(), wrist.day.guestTurn, wrist.stopAvailable, wrist.armed, labels) {
        publish()
        if (watch && wrist.status.isNotEmpty() && !wrist.day.guestTurn) {
            withContext(Dispatchers.Main) {
                while (isActive) {
                    delay(450)
                    publish()
                }
            }
        }
    }
}
