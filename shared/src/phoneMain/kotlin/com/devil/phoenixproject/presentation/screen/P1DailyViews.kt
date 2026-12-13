package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.devil.phoenixproject.data.ble.InnodigymP1DiagnosticResult
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.stringResource
import projectphoenix.shared.generated.resources.*

@Composable
private fun Caption(text: String, warning: Boolean = false) {
    Text(text, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge,
        color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

internal enum class P1WatchGuide { PhoneCheck, OpenWatch, Native, LiveActivity }

// Installation alone does not establish a live Watch session or verify Stop.
internal fun watchGuide(armed: Boolean, status: Map<String, String>): P1WatchGuide = when {
    status["installed"] != "1" -> P1WatchGuide.LiveActivity
    !armed -> P1WatchGuide.PhoneCheck
    status["paired"] != "1" || status["reachable"] != "1" -> P1WatchGuide.OpenWatch
    else -> P1WatchGuide.Native
}

private val P1WatchGuide.title get() = when (this) {
    P1WatchGuide.PhoneCheck -> Res.string.p1_check_title
    P1WatchGuide.Native -> Res.string.p1_watch_armed
    else -> Res.string.p1_verified
}

private val P1Wrist.guide get() = watchGuide(armed, status)

private val P1WatchGuide.hint get() = when (this) {
    P1WatchGuide.PhoneCheck -> Res.string.p1_watch_phone_check
    P1WatchGuide.OpenWatch -> Res.string.p1_watch_open
    P1WatchGuide.Native -> Res.string.p1_watch_native
    P1WatchGuide.LiveActivity -> Res.string.p1_watch_live
}

@Composable
private fun Title(text: String) {
    Text(text, Modifier.fillMaxWidth().semantics { heading() }, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
}

@Composable
private fun Action(text: String, enabled: Boolean = true, primary: Boolean = false, click: () -> Unit) {
    PhoenixButton(text, click, Modifier.fillMaxWidth(),
        if (primary) PhoenixButtonStyle.Primary else PhoenixButtonStyle.Secondary,
        enabled = enabled, height = 56.dp)
}

@Composable
internal fun P1DailyPanel(
    state: P1DailyState, onDismiss: () -> Unit, onRetry: () -> Unit, onSave: (String) -> Unit,
    onFinish: () -> Unit, wrist: P1Wrist? = null, onControl: () -> Unit = {},
    options: @Composable ColumnScope.() -> Unit,
) {
    val turn = state.turn
    val turnName = if (state.guestTurn) state.guestName else stringResource(Res.string.p1_day_me)
    val other = if (state.guestTurn) state.owner else state.guest
    val otherName = if (state.guestTurn) stringResource(Res.string.p1_day_me) else state.guestName
    val next = turn.next
    val review = state.review
    val active = state.active
    val failure = state.failure
    val busy = wrist?.inFlight == true
    val moving = wrist?.stopAvailable == true
    val canClose = !busy && !state.saving && active == null && !state.uncertain && review == null
    var now by remember { mutableLongStateOf(currentTimeMillis()) }
    LaunchedEffect(turn.until, other.until) {
        do {
            now = currentTimeMillis()
            delay(400)
        } while (now < maxOf(turn.until, other.until))
    }
    val left = turn.remaining(now)
    val page = when {
        state.uncertain -> "lost"
        busy && active == null -> "checking"
        state.menu && state.changeable -> "menu"
        failure != null && !state.manual -> "failed"
        !state.linked && !state.manual -> "search"
        active != null -> "active"
        !state.safe -> "checking"
        review != null -> "confirm"
        turn.finished -> "complete"
        left > 0 -> "rest"
        else -> "next"
    }
    val menu = page == "menu"
    P1PanelFrame(
        if (menu) stringResource(Res.string.p1_day_setting) else listOfNotNull(
            turnName.takeIf { state.guestName.isNotEmpty() },
            turn.day?.name ?: stringResource(if (state.manual) Res.string.p1_day_local else Res.string.p1_trainer_name)
        ).joinToString(" · "),
        stopEnabled = moving, onStop = { wrist?.stop() },
        onDismiss = { if (menu) state.menu = false else onDismiss() },
        onChoose = if (state.changeable && !menu && !busy) ({
            if (state.changeable && wrist?.inFlight != true) state.menu = true
        }) else null,
        chooseLabel = stringResource(Res.string.p1_day_setting),
        page = page, linked = state.linked && !menu, allowDismiss = canClose,
    ) {
        when (page) {
            "lost" -> {
                Title(stringResource(Res.string.p1_day_uncertain))
                Caption(stringResource(Res.string.p1_stop_warning), true)
                Action(stringResource(Res.string.p1_day_idle), primary = true) {
                    state.uncertain = false
                    onRetry()
                }
            }
            "menu" -> options()
            "failed" -> {
                Title(stringResource(Res.string.p1_trainer_name))
                Caption(stringResource(when (failure) {
                    InnodigymP1DiagnosticResult.BluetoothUnavailable -> Res.string.p1_diagnostics_bluetooth_unavailable
                    InnodigymP1DiagnosticResult.NotFound -> Res.string.p1_diagnostics_not_found
                    else -> Res.string.p1_diagnostics_failed
                }))
                Action(stringResource(Res.string.p1_day_retry), primary = true) { onRetry() }
                Action(stringResource(Res.string.p1_day_manual)) { state.manual = true }
            }
            "search", "checking" -> {
                Caption(stringResource(if (state.linked) Res.string.p1_day_check else Res.string.p1_day_status))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (wrist?.enabled != true) Caption(stringResource(Res.string.p1_day_device))
                if (state.linked) Caption(stringResource(Res.string.p1_stop_warning))
            }
            "active" -> {
                Title(next?.exercise ?: stringResource(Res.string.p1_day_blank))
                Caption(stringResource(Res.string.p1_running))
                WorkoutMetric(active?.reps?.toString() ?: "–")
                active?.load?.let { Caption(stringResource(Res.string.p1_reported_load, it.kg, it.mode.label())) }
                Caption(stringResource(if (moving) Res.string.p1_stop_warning else Res.string.p1_day_device))
            }
            "confirm" -> {
                Title(next?.exercise ?: stringResource(Res.string.p1_day_blank))
                DailyCheck(state, requireNotNull(review), onSave)
            }
            else -> {
                val data = state.load
                if (state.missed) Caption(stringResource(Res.string.p1_day_skipped), true)
                if (left > 0 && !turn.finished) {
                    Caption(stringResource(Res.string.p1_rest))
                    WorkoutMetric(formatRestTime(left), color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        TextButton({ turn.until += 15_000 }, Modifier.semantics {
                            contentDescription = "+15 s"
                        }) { Text("+15 s") }
                        TextButton({ turn.until = 0L }) { Text(stringResource(Res.string.rest_skip)) }
                    }
                }
                if (!turn.finished) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        turn.day?.let {
                            Caption(stringResource(Res.string.p1_day_next) + "  ${turn.index + 1}/${it.sets.size}")
                        }
                        Title(next?.exercise ?: stringResource(Res.string.p1_day_blank))
                        if (!next?.setup.isNullOrBlank()) Caption(next!!.setup)
                        val goal = listOfNotNull(
                            next?.kg?.let { "$it " + stringResource(Res.string.weight_kg_per_cable) },
                            next?.reps?.let { "× $it" }, next?.rir?.let { "RIR $it" }
                        ).joinToString(" · ")
                        if (goal.isNotBlank()) Caption(goal)
                    }
                    if (!state.manual && next?.bodyweight != true) {
                        if (next?.kg == null && left == 0 && data != null) {
                            WorkoutMetric(data.kg.toString())
                            Caption(stringResource(Res.string.weight_kg_per_cable) + " · " + data.mode.label())
                        } else if (data != null) {
                            Caption(stringResource(Res.string.p1_reported_load, data.kg, data.mode.label()))
                        }
                        if (data == null || next?.kg != null && next.kg != data.kg)
                            Caption(stringResource(Res.string.p1_day_mismatch), true)
                        if (wrist?.armed == true) {
                            Caption(stringResource(wrist.guide.title))
                            if (data?.mode != com.devil.phoenixproject.data.ble.InnodigymP1Mode.Standard ||
                                data.kg !in 2..10) Caption(stringResource(Res.string.p1_watch_intro))
                            else Caption(stringResource(wrist.guide.hint))
                        } else {
                            Caption(stringResource(Res.string.p1_day_device))
                            if (wrist != null && state.guestName.isEmpty() && left == 0) {
                                Action(stringResource(Res.string.p1_watch_enable), click = onControl)
                            }
                        }
                    }
                }
                if (turn.index > 0) {
                    val last = turn.log.sets.last()
                    Caption(listOfNotNull(stringResource(Res.string.p1_saved_sets, turn.index),
                        last.kg?.let { "$it kg" }, "× ${last.reps}", last.rir?.let { "RIR $it" }).joinToString(" · "))
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (otherName.isNotEmpty()) {
                        val clock = other.remaining(now).takeIf { it > 0 }?.let { "  ·  " + formatRestTime(it) }.orEmpty()
                        val label = if (state.guestTurn) stringResource(Res.string.p1_day_solo)
                            else stringResource(Res.string.p1_day_turn, otherName)
                        Action(label + clock, primary = left > 0 || turn.finished) { state.swap() }
                    }
                    if (!turn.finished) {
                        val manual = state.manual || next?.bodyweight == true
                        Action(stringResource(if (manual) Res.string.p1_day_done else Res.string.p1_log_manual),
                            primary = manual) { state.manualEntry(currentTimeMillis()) }
                    }
                    if (turn.index > 0 && !state.guestTurn) {
                        if (turn.finished) Action(stringResource(Res.string.p1_day_finish), primary = true) { onFinish() }
                        else TextButton(onFinish, Modifier.fillMaxWidth()) { Text(stringResource(Res.string.p1_day_finish)) }
                    }
                    if (state.manual) TextButton(onRetry, Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.p1_connect_direct))
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyCheck(state: P1DailyState, check: P1Check, onSave: (String) -> Unit) {
    val editable = state.pending == null && !state.saving
    if (!check.bodyweight) {
        val load = check.load
        if (load == null) {
            OutlinedTextField(check.weight, check::setKg, Modifier.fillMaxWidth(), enabled = editable,
                label = { Text(stringResource(Res.string.p1_day_load)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        } else Caption(stringResource(Res.string.p1_reported_load, load.kg, load.mode.label()))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton({ check.setReps(((check.reps ?: 1) - 1).toString()) },
            Modifier.size(54.dp), enabled = editable && (check.reps ?: 0) > 1) {
            Icon(Icons.Default.Remove, stringResource(Res.string.p1_remove_rep))
        }
        OutlinedTextField(check.count, check::setReps, Modifier.weight(1f), enabled = editable,
            label = { Text(stringResource(Res.string.p1_actual_reps)) }, singleLine = true,
            textStyle = MaterialTheme.typography.displayMedium.copy(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        FilledTonalIconButton({ check.setReps(((check.reps ?: 0) + 1).toString()) },
            Modifier.size(54.dp), enabled = editable && (check.reps ?: 0) < 999) {
            Icon(Icons.Default.Add, stringResource(Res.string.p1_add_rep))
        }
    }
    if (state.saving) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    } else if (state.pending != null) {
        Caption(stringResource(Res.string.p1_save_failed), true)
        Action(stringResource(Res.string.p1_day_retry), primary = true) { onSave("") }
    } else {
        if (check.settling) Caption(if (check.queued != null)
            stringResource(Res.string.p1_day_wait, check.reps ?: 0) else stringResource(Res.string.p1_wait_reps))
        else if (check.reps == null) Caption(stringResource(Res.string.p1_enter_reps))
        Caption(stringResource(Res.string.p1_day_rir))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("0", "1", "2", "3", "4+").forEach { option ->
                Button({ check.choose(option)?.let(onSave) },
                    Modifier.weight(1f).heightIn(min = 56.dp).semantics {
                        selected = check.queued == option
                        contentDescription = "RIR $option"
                    }, enabled = check.ready, contentPadding = PaddingValues(0.dp),
                    colors = ButtonDefaults.buttonColors(containerColor =
                        if (check.queued == option) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                ) { Text(option, style = MaterialTheme.typography.titleLarge) }
            }
        }
        Action(stringResource(Res.string.p1_day_no_rir), check.ready) { check.choose("")?.let(onSave) }
        TextButton({ state.review = null }, Modifier.fillMaxWidth(), enabled = !check.settling) {
            Text(stringResource(Res.string.p1_day_discard))
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun P1DailyOptions(
    state: P1DailyState, coach: P1Coach, sync: P1Sync?, syncing: Boolean, refresh: (Boolean) -> Unit,
    watch: Boolean, setWatch: (Boolean) -> Unit, routines: List<Routine>,
    choose: (Routine?, P1Day?) -> Unit, remote: () -> Unit,
    wrist: P1Wrist, onControl: () -> Unit,
) {
    if (state.guestTurn) {
        Caption(stringResource(Res.string.p1_day_guest_hint))
        Action(stringResource(Res.string.p1_day_solo)) { state.swap() }
        return
    }
    if (wrist.enabled) {
        Title(stringResource(wrist.guide.title))
        Caption(stringResource(wrist.guide.hint))
        Action(stringResource(Res.string.p1_watch_disable), !wrist.inFlight, click = onControl)
        return
    }
    val clipboard = LocalClipboardManager.current
    var invalid by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var guestName by remember { mutableStateOf(state.guestName) }
    val guest = stringResource(Res.string.p1_day_guest)
    val active = (sync == P1Sync.Ok || coach.paired) && sync != P1Sync.Unpaired
    if (coach.available) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                sync is P1Sync.Pair -> Caption(stringResource(Res.string.p1_day_pending) + "  " + sync.code)
                sync == P1Sync.Failed || sync == P1Sync.Offline ->
                    Caption(stringResource(if (coach.waiting) Res.string.p1_day_offline else Res.string.p1_day_error), true)
                active -> Caption(stringResource(Res.string.p1_day_synced))
            }
            Action(stringResource(if (active) Res.string.p1_day_refresh else Res.string.p1_day_connect),
                enabled = !syncing, primary = !active) { refresh(!active) }
            if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.p1_day_live), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Switch(watch, setWatch)
    }
    if (watch && wrist.status.isNotEmpty() && !state.manual && state.guestName.isEmpty() &&
        !state.turn.finished && state.turn.next?.bodyweight != true) {
        Action(stringResource(Res.string.p1_watch_enable), click = onControl)
        Caption(stringResource(Res.string.p1_watch_intro))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(guestName, { guestName = it.take(24) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(Res.string.p1_day_guest_name)) },
            enabled = state.guest.index == 0, singleLine = true)
        Action(stringResource(Res.string.p1_day_duo)) {
            state.guestName = guestName.trim().ifBlank { guest }
            state.menu = false
        }
        Caption(stringResource(Res.string.p1_day_guest_hint))
        if (watch) Caption(stringResource(Res.string.p1_day_watch_hint))
    }
    if (state.owner.index == 0) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.owner.day != null) Action(stringResource(Res.string.p1_free)) { choose(null, null) }
            coach.cachedPlan()?.let { plan -> Action(plan.name) { choose(null, plan) } }
            Action(stringResource(Res.string.p1_day_import)) {
                val input = clipboard.getText()?.text.orEmpty().trim()
                val plan = if (input.length in 2..65536) runCatching {
                    Json.decodeFromString<P1Day>(input).takeIf { it.validFor(state.owner.today) }
                }.getOrNull() else null
                invalid = plan == null
                if (plan != null) choose(null, plan)
            }
            if (invalid) Caption(stringResource(Res.string.p1_day_invalid), true)
            Caption(stringResource(Res.string.p1_day_paste))
            for (routine in routines) Action(routine.name) { choose(routine, null) }
        }
    }
    coach.latest()?.let { last ->
        Action(stringResource(if (copied) Res.string.p1_day_copied else Res.string.p1_day_copy)) {
            clipboard.setText(AnnotatedString(Json.encodeToString(P1DayLog.serializer(), last)))
            copied = true
        }
    }
    if (state.owner.index == 0 && state.guestName.isEmpty()) {
        Action(stringResource(Res.string.p1_day_remote)) { remote() }
    }
}

private const val CHECK_HOLD_MS = 1_200L

internal fun checkHoldReady(
    elapsed: Long, initial: String, current: String, eligible: Boolean, foreground: Boolean,
) = elapsed >= CHECK_HOLD_MS && initial == current && eligible && foreground

/** Single-touch hold. Recomposition for the same check must not restart the gesture. */
@Composable
private fun PhoneStopHold(wrist: P1Wrist, revision: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val label = stringResource(Res.string.p1_watch_hold)
    val confirm = stringResource(Res.string.p1_watch_confirm)
    val cue = stringResource(Res.string.p1_watch_phone_check)
    var pressed by remember(wrist, revision) { mutableStateOf<TimeMark?>(null) }
    var accessible by remember(wrist, revision) { mutableStateOf<TimeMark?>(null) }
    var progress by remember(wrist, revision) { mutableFloatStateOf(0f) }
    val started = pressed ?: accessible
    LaunchedEffect(started) {
        progress = 0f
        if (started != null) {
            while (progress < 1f) {
                progress = (started.elapsedNow().inWholeMilliseconds / CHECK_HOLD_MS.toFloat()).coerceIn(0f, 1f)
                if (progress < 1f) delay(24)
            }
        }
    }
    LaunchedEffect(accessible) {
        if (accessible != null) {
            delay(8_000)
            accessible = null
        }
    }
    fun confirmHold(start: TimeMark): Boolean =
        checkHoldReady(start.elapsedNow().inWholeMilliseconds, revision, wrist.checkRevision,
            wrist.canCheckStart, lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) &&
            wrist.phoneCheckStart(revision)

    val colors = MaterialTheme.colorScheme
    val text = if (accessible != null) confirm else label
    Surface(
        color = colors.primary, contentColor = colors.onPrimary, shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "$text. $cue"
                // Screen readers synthesize clicks without down/up events. The
                // first action only opens confirmation. Waiting never starts.
                onClick(label = text) {
                    val first = accessible
                    when {
                        pressed != null -> false
                        first == null || first.elapsedNow().inWholeMilliseconds >= 8_000L -> {
                            accessible = TimeSource.Monotonic.markNow()
                            true
                        }
                        first.elapsedNow().inWholeMilliseconds < CHECK_HOLD_MS -> false
                        else -> {
                            accessible = null
                            confirmHold(first)
                        }
                    }
                }
            }
            .pointerInput(wrist, revision, lifecycle) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (currentEvent.changes.size != 1 || !wrist.canCheckStart ||
                        wrist.checkRevision != revision || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        return@awaitEachGesture
                    }
                    down.consume()
                    accessible = null
                    val start = TimeSource.Monotonic.markNow()
                    pressed = start
                    try {
                        val cancelled = withTimeoutOrNull(CHECK_HOLD_MS + 1L) {
                            do {
                                val touch = awaitPointerEvent().changes.singleOrNull()
                                if (touch == null || touch.id != down.id || !touch.pressed || touch.isConsumed ||
                                    touch.position.x !in 0f..size.width.toFloat() ||
                                    touch.position.y !in 0f..size.height.toFloat() ||
                                    (touch.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                                    !wrist.canCheckStart || wrist.checkRevision != revision) break
                                if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) break
                            } while (true)
                            true
                        }
                        if (cancelled == null) confirmHold(start)
                    } finally {
                        pressed = null
                    }
                }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
            if (started != null) LinearProgressIndicator(
                progress = { progress }, color = colors.onPrimary, trackColor = colors.primary,
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
internal fun P1WatchCheck(wrist: P1Wrist, cancel: () -> Unit) {
    val machine = wrist.machine
    val revision = wrist.checkRevision
    P1PanelFrame(
        stringResource(Res.string.p1_check_title), stopEnabled = wrist.stopAvailable,
        onStop = { wrist.stop() }, onDismiss = cancel, allowDismiss = !wrist.inFlight,
        page = if (wrist.trialActive) "trial" else "check", linked = machine != null,
    ) {
        when {
            machine == null -> {
                Caption(stringResource(Res.string.p1_day_status))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            machine.stopping -> Title(stringResource(Res.string.p1_stopping))
            wrist.checkRunning -> {
                Text(stringResource(Res.string.p1_watch_stop_here),
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
                    style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
                Caption(stringResource(Res.string.p1_running))
            }
            !machine.mayBeRunning && !machine.canConfigure ->
                Caption(stringResource(Res.string.p1_control_failed), true)
            wrist.trialActive || wrist.inFlight -> {
                Caption(stringResource(Res.string.p1_awaiting_machine))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            wrist.canCheckStart -> {
                if (wrist.probe.checkFailed) Caption(stringResource(Res.string.p1_check_failed), true)
                Caption(stringResource(Res.string.p1_watch_phone_check))
                PhoneStopHold(wrist, revision)
            }
            wrist.canCheckLoad -> {
                P1MachineReadout(machine)
                Action(stringResource(Res.string.p1_prepare_check), primary = true) {
                    if (wrist.canCheckLoad && wrist.checkRevision == revision) wrist.phoneCheckLoad(revision)
                }
            }
            !machine.canStart || machine.setArmed && wrist.probe.ready ->
                Caption(stringResource(Res.string.p1_watch_manual_check))
            else -> {
                Caption(stringResource(Res.string.p1_awaiting_machine))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
