package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.devil.phoenixproject.presentation.viewmodel.MainViewModel
import com.russhwolf.settings.Settings
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.datetime.*
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.*

/** The calendar may change with no navigation, including overnight in the background. */
@Composable
internal fun rememberP1Date(): LocalDate {
    fun current() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    var date by remember { mutableStateOf(current()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) date = current()
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    LaunchedEffect(date) {
        val midnight = date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(TimeZone.currentSystemDefault())
        delay((midnight - Clock.System.now()).inWholeMilliseconds.coerceAtLeast(0L) + 100L)
        date = current()
    }
    return date
}

internal data class P1HomePlan(val plan: P1Day, val index: Int) {
    val next get() = plan.sets[index]

    @Composable
    fun detail(): String = listOfNotNull(
        next.exercise,
        next.reps?.let { stringResource(Res.string.recovery_reps_count, it) },
        next.kg?.let { "$it " + stringResource(Res.string.weight_kg_per_cable) },
        next.rir?.let { "RIR $it" },
    ).joinToString(" · ")

    @Composable
    fun progress(): String {
        val step = stringResource(Res.string.rest_set_of, index + 1, plan.sets.size)
        return if (index == 0) step else stringResource(Res.string.rest_resume) + " · " + step
    }
}

internal fun P1Coach.preview(): P1HomePlan? {
    val plan = activePlan() ?: return null
    val last = latest()?.takeIf { !it.complete && plan.matches(it) }
    val index = last?.sets?.size ?: 0
    return if (index in plan.sets.indices) P1HomePlan(plan, index) else null
}

/** Read the same frozen workout as the training panel. Never open the BLE link here. */
@Composable
internal fun rememberP1Home(viewModel: MainViewModel, profile: String, date: LocalDate): P1HomePlan? {
    val prefs: Settings = koinInject()
    val coach = remember(viewModel, prefs, profile, date) {
        P1Coach(prefs, profile, date.toString()) { viewModel.isRoutineResumeProfileCurrent(profile) }
    }
    var plan by remember(coach) { mutableStateOf(coach.preview()) }
    var refreshed by remember(coach) { mutableIntStateOf(0) }
    P1WatchSeed.Bind(coach, inSession = false, revision = refreshed) { true }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var visible by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) visible = true
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) visible = false
        }
        lifecycle.addObserver(listener)
        onDispose { lifecycle.removeObserver(listener) }
    }
    LaunchedEffect(coach, visible) {
        if (!visible) return@LaunchedEffect
        plan = coach.preview()
        if (coach.paired) {
            coach.sync()
            plan = coach.preview()
            refreshed++
        }
    }
    return plan.takeIf { viewModel.isRoutineResumeProfileCurrent(profile) }
}

// Installed only after the host has resolved its startup dependencies. A Watch
// read must never start Koin, open a database or perform a network request.
interface P1WatchSeedObserver {
    fun planChanged()
}

object P1WatchSeed {
    private var home: (() -> Map<String, String>)? = null
    private var session: (() -> Map<String, String>)? = null
    private var listener: P1WatchSeedObserver? = null

    fun observe(observer: P1WatchSeedObserver) { listener = observer }

    fun read(): Map<String, String> = runCatching {
        (session ?: home)?.invoke().orEmpty()
    }.getOrDefault(emptyMap())

    @Composable
    internal fun Bind(
        coach: P1Coach, inSession: Boolean, revision: Any?, current: () -> Boolean,
    ) {
        val owner by rememberUpdatedState(current)
        DisposableEffect(coach, inSession) {
            val read = { coach.watchSeed(owner) }
            if (inSession) session = read else home = read
            onDispose {
                if (session === read) session = null
                if (home === read) home = null
                listener?.planChanged()
            }
        }
        LaunchedEffect(coach, revision) { listener?.planChanged() }
    }
}
