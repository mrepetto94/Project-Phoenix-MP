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
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.presentation.components.PhoenixActionShape
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.util.isCompactAccessibilityLayout
import com.devil.phoenixproject.ui.theme.Spacing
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
private fun Detail(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun QuietAction(label: String, enabled: Boolean = true, click: () -> Unit) {
    TextButton(click, Modifier.fillMaxWidth().heightIn(min = Spacing.huge), enabled = enabled) {
        Text(label, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SetHeading(turn: P1Turn, preview: Boolean = false, resting: Boolean = false) {
    val next = turn.next
    val number = turn.index + 1
    val order = when {
        resting -> stringResource(Res.string.p1_day_next) +
            turn.day?.let { " · $number/${it.sets.size}" }.orEmpty()
        turn.day != null -> stringResource(Res.string.hud_set_of, number, turn.day.sets.size)
        else -> stringResource(Res.string.set_ready_set_numbered, number)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Detail(listOfNotNull(order,
            if (next?.warmup == true) stringResource(Res.string.hrm_phase_warmup) else null,
            if (next?.bodyweight == true) stringResource(Res.string.label_bodyweight) else null,
        ).joinToString(" · "))
        Title(next?.exercise ?: stringResource(Res.string.p1_day_blank))
        if (preview && next != null) {
            if (next.setup.isNotBlank()) Detail(next.setup)
            val target = listOfNotNull(
                next.kg?.let { "$it " + stringResource(Res.string.weight_kg_per_cable) },
                next.reps?.let { stringResource(Res.string.analytics_pr_reps, it) },
                next.rir?.let { "RIR $it" },
            )
            if (target.isNotEmpty()) Caption(
                (listOf(stringResource(Res.string.exercise_edit_target)) + target).joinToString(" · ")
            )
        }
    }
}

@Composable
private fun SetReceipt(turn: P1Turn, guest: Boolean) {
    val last = turn.log.sets.lastOrNull() ?: return
    val summary = listOfNotNull(
        last.exercise.takeIf { it != turn.next?.exercise },
        last.kg?.let { "$it " + stringResource(Res.string.weight_kg_per_cable) },
        stringResource(Res.string.analytics_pr_reps, last.reps),
        last.rir?.let { "RIR $it" },
    )
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }, verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Text(
            stringResource(if (guest) Res.string.p1_day_guest_sets else Res.string.p1_saved_sets, turn.index),
            Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary,
        )
        Detail(summary.joinToString(" · "))
    }
}

@Composable
private fun DailyRest(turn: P1Turn, left: Int) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        Caption(stringResource(Res.string.p1_rest))
        WorkoutMetric(formatRestTime(left), color = MaterialTheme.colorScheme.primary)
        val more = stringResource(Res.string.p1_more_rest)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            TextButton({ turn.until += 15_000 }, Modifier.weight(1f).heightIn(min = Spacing.huge)
                .semantics { contentDescription = more }) { Text("+15 s") }
            TextButton({ turn.until = 0L }, Modifier.weight(1f).heightIn(min = Spacing.huge)) {
                Text(stringResource(Res.string.rest_skip), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun PhoneSetControls(wrist: P1Wrist, grant: P1PhoneGrant) {
    val range = InnodigymP1Mode.Standard.allowedKg
    var selected by remember(grant) { mutableIntStateOf(grant.target ?: grant.kg) }
    val editing = selected != grant.kg
    if (grant.target == null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton({ selected-- }, Modifier.size(Spacing.huge), enabled = selected > range.first) {
                Icon(Icons.Default.Remove, stringResource(Res.string.cd_decrease_weight))
            }
            Detail(
                if (editing) stringResource(Res.string.p1_load_draft) + " · " + selected + " " +
                    stringResource(Res.string.weight_kg_per_cable)
                else stringResource(Res.string.p1_watch_intro),
                Modifier.weight(1f),
            )
            FilledTonalIconButton({ selected++ }, Modifier.size(Spacing.huge), enabled = selected < range.last) {
                Icon(Icons.Default.Add, stringResource(Res.string.cd_increase_weight))
            }
        }
    }
    if (editing) {
        val shown = selected
        Action(stringResource(Res.string.p1_phone_apply, shown), primary = true) {
            if (selected == shown) wrist.phoneLoad(grant, shown)
        }
    } else {
        key(grant) { PhoneStartHold(wrist, grant.revision, grant) }
    }
}

@Composable
private fun MachineLoad(state: P1DailyState, wrist: P1Wrist?, resting: Boolean, onControl: () -> Unit) {
    val data = state.load
    val prescribed = state.turn.next?.kg
    val mismatch = data == null || (prescribed != null && prescribed != data.kg)
    val eligible = wrist != null && wrist.targetSupported && state.guestName.isEmpty() &&
        data != null && data.mode == InnodigymP1Mode.Standard && data.mode.supportsKg(data.kg)
    val local = wrist?.phoneGrant()
    // Only a current symmetrical readback occupies the large numeric slot.
    // During recovery the clock owns it, and the target stays labelled.
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
        if (data != null && !resting) {
            Detail(stringResource(Res.string.p1_day_machine))
            WorkoutMetric(data.kg.toString())
            Caption(stringResource(Res.string.weight_kg_per_cable) + " · " + data.mode.label())
        } else if (data != null) {
            Detail(stringResource(Res.string.p1_reported_load, data.kg, data.mode.label()))
        }
        if (mismatch && local == null) Caption(stringResource(Res.string.p1_day_mismatch), true)
    }
    if (resting) return
    if (wrist != null && !wrist.targetSupported) {
        Detail(stringResource(Res.string.p1_day_manual_load))
    } else if (wrist?.phoneOnly == true) {
        when {
            local != null -> PhoneSetControls(wrist, local)
            !eligible -> Detail(stringResource(Res.string.p1_day_device))
            else -> Detail(stringResource(Res.string.p1_awaiting_machine))
        }
    } else if (wrist?.armed == true) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
            Caption(stringResource(wrist.guide.title))
            when {
                data == null -> Unit
                data.mode != InnodigymP1Mode.Standard || data.kg !in 2..10 ->
                    Detail(stringResource(Res.string.p1_watch_intro))
                wrist.guide != P1WatchGuide.Native || mismatch -> Detail(stringResource(wrist.guide.hint))
                else -> Unit
            }
        }
    } else if (eligible) {
        Action(stringResource(Res.string.p1_phone_enable), primary = true, click = onControl)
    } else {
        Detail(stringResource(Res.string.p1_day_device))
    }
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
    val busy = wrist?.inFlight == true || state.direct?.snapshot?.get("busy") == "1"
    val moving = wrist?.stopAvailable == true
    val canClose = !busy && !state.saving && active == null && !state.uncertain && review == null
    var now by remember { mutableLongStateOf(currentTimeMillis()) }
    val restEnd = if (turn.finished) 0L else turn.until
    val otherEnd = if (otherName.isEmpty() || other.finished) 0L else other.until
    LaunchedEffect(restEnd, otherEnd) {
        do {
            now = currentTimeMillis()
            delay(400)
        } while (now < maxOf(restEnd, otherEnd))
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
    val native = LocalP1Phone.current
    if (native != null && state.direct != null) {
        if (menu) {
            Column(Modifier.fillMaxSize(), content = options)
            return
        }
        NativeP1Session(native, page, state, requireNotNull(state.direct), left, canClose, onDismiss, onRetry, onSave, onFinish)
        return
    }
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
        page = if (state.guestTurn) "guest-$page" else page, linked = state.linked && !menu, allowDismiss = canClose,
    ) {
        when (page) {
            "lost" -> {
                Title(stringResource(Res.string.p1_day_uncertain))
                Caption(stringResource(Res.string.p1_stop_warning), true)
                Action(stringResource(Res.string.p1_day_idle), primary = true) {
                    state.uncertain = false
                    if (!state.manual) onRetry()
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
                SetHeading(turn)
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
                    Caption(stringResource(Res.string.p1_running))
                    WorkoutMetric(active?.reps?.toString() ?: "–")
                    Detail(stringResource(Res.string.label_reps))
                }
                active?.load?.let { Caption(stringResource(Res.string.p1_reported_load, it.kg, it.mode.label())) }
                Caption(stringResource(if (moving) Res.string.p1_stop_warning else Res.string.p1_day_device))
            }
            "confirm" -> {
                SetHeading(turn)
                DailyCheck(state, requireNotNull(review), onSave)
            }
            else -> {
                val resting = page == "rest"
                if (state.missed) Caption(stringResource(Res.string.p1_day_skipped), true)
                if (turn.finished) {
                    Title(stringResource(Res.string.rest_workout_complete))
                    SetReceipt(turn, state.guestTurn)
                } else {
                    if (resting) {
                        SetReceipt(turn, state.guestTurn)
                        DailyRest(turn, left)
                    }
                    SetHeading(turn, preview = true, resting = resting)
                    if (!state.manual && next?.bodyweight != true) {
                        MachineLoad(state, wrist, resting, onControl)
                    }
                    if (!resting) SetReceipt(turn, state.guestTurn)
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)) {
                    if (otherName.isNotEmpty()) {
                        val otherRest = if (other.finished) 0 else other.remaining(now)
                        val label = if (state.guestTurn) stringResource(Res.string.p1_day_solo)
                            else stringResource(Res.string.p1_day_turn, otherName)
                        val clock = if (otherRest > 0) " · " + formatRestTime(otherRest) else ""
                        Action(label + clock, primary = (resting && otherRest == 0) || (turn.finished && state.guestTurn)) {
                            state.swap()
                        }
                    }
                    if (!turn.finished) {
                        val manual = state.manual || next?.bodyweight == true
                        val record = { state.manualEntry(currentTimeMillis()) }
                        if (manual) Action(stringResource(Res.string.p1_day_done), primary = !resting, click = record)
                        else if (state.missed) Action(stringResource(Res.string.p1_log_manual), click = record)
                        else QuietAction(stringResource(Res.string.p1_log_manual), click = record)
                    }
                    if (turn.index > 0 && !state.guestTurn) {
                        when {
                            turn.finished && turn.log.complete ->
                                Action(stringResource(Res.string.action_close), primary = true, click = onDismiss)
                            turn.finished ->
                                Action(stringResource(Res.string.p1_day_finish), primary = true, click = onFinish)
                            else -> QuietAction(stringResource(Res.string.p1_day_finish), click = onFinish)
                        }
                    }
                    if (state.manual && (!turn.finished || otherName.isNotEmpty())) {
                        QuietAction(stringResource(Res.string.p1_connect_direct), click = onRetry)
                    }
                }
            }
        }
    }
}

@Composable
private fun DailyCheck(state: P1DailyState, check: P1Check, onSave: (String) -> Unit) {
    val editable = state.pending == null && !state.saving
    val compact = isCompactAccessibilityLayout()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
        if (!check.bodyweight) {
            val load = check.load
            if (load == null) {
                OutlinedTextField(check.weight, check::setKg, Modifier.fillMaxWidth(), enabled = editable,
                    label = { Text(stringResource(Res.string.p1_day_load)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            } else Detail(stringResource(Res.string.p1_reported_load, load.kg, load.mode.label()))
        }
        val repsLabel = stringResource(Res.string.p1_actual_reps)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small),
            verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton({ check.setReps(((check.reps ?: 1) - 1).toString()) },
                Modifier.size(Spacing.huge), enabled = editable && (check.reps ?: 0) > 1) {
                Icon(Icons.Default.Remove, stringResource(Res.string.p1_remove_rep))
            }
            OutlinedTextField(check.count, check::setReps, Modifier.weight(1f)
                .semantics { contentDescription = repsLabel }, enabled = editable, singleLine = true,
                textStyle = (if (compact) MaterialTheme.typography.headlineMedium
                    else MaterialTheme.typography.displayMedium).copy(textAlign = TextAlign.Center, fontFeatureSettings = "tnum"),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            FilledTonalIconButton({ check.setReps(((check.reps ?: 0) + 1).toString()) },
                Modifier.size(Spacing.huge), enabled = editable && (check.reps ?: 0) < 999) {
                Icon(Icons.Default.Add, stringResource(Res.string.p1_add_rep))
            }
        }
        val status = when {
            state.saving -> stringResource(Res.string.p1_day_saving)
            check.settling && check.queued != null -> stringResource(Res.string.p1_day_wait, check.reps ?: 0)
            check.settling -> stringResource(Res.string.p1_wait_reps)
            check.reps == null -> stringResource(Res.string.p1_enter_reps)
            else -> repsLabel
        }
        Detail(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    when {
        state.saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
        state.pending != null -> {
            Caption(stringResource(Res.string.p1_save_failed), true)
            Action(stringResource(Res.string.p1_day_retry), primary = true) { onSave("") }
        }
        else -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                Text(stringResource(Res.string.p1_day_rir), Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                if (state.guestTurn) Detail(stringResource(Res.string.p1_day_guest_hint))
                else if (check.ready && !check.settling) Detail(stringResource(Res.string.p1_day_rir_save))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val columns = if (compact || maxWidth < 272.dp) 3 else 5
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                        for (row in listOf("0", "1", "2", "3", "4+").chunked(columns)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
                                for (option in row) {
                                    val chosen = check.queued == option
                                    val colors = MaterialTheme.colorScheme
                                    Button(
                                        { check.choose(option)?.let(onSave) },
                                        Modifier.weight(1f).heightIn(min = 56.dp).semantics {
                                            selected = chosen
                                            contentDescription = "RIR $option"
                                        },
                                        enabled = check.ready, contentPadding = PaddingValues(Spacing.extraSmall),
                                        shape = PhoenixActionShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (chosen) colors.primary else colors.surfaceContainerHighest,
                                            contentColor = if (chosen) colors.onPrimary else colors.primary,
                                        ),
                                    ) { Text(option, style = MaterialTheme.typography.titleLarge) }
                                }
                            }
                        }
                    }
                }
                val noRir = check.queued == ""
                Action(stringResource(Res.string.p1_day_no_rir), check.ready, primary = noRir) {
                    check.choose("")?.let(onSave)
                }
                QuietAction(stringResource(Res.string.p1_day_discard), enabled = !check.settling) {
                    state.review = null
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
internal fun P1DailyOptions(
    state: P1DailyState, coach: P1Coach, sync: P1Sync?, syncing: Boolean, waiting: Boolean, refresh: (Boolean) -> Unit,
    watch: Boolean, setWatch: (Boolean) -> Unit, routines: List<Routine>,
    choose: (Routine?, P1Day?) -> Unit, remote: () -> Unit,
    wrist: P1Wrist, onControl: () -> Unit,
) {
    val native = LocalP1Phone.current
    if (native != null && state.direct != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val clipboard = LocalClipboardManager.current
        val turn = state.turn
        val fields = mutableMapOf("page" to "menu", "name" to "Opzioni", "guest" to state.guestName)
        val actions = mutableMapOf<String, (String) -> Unit>()
        val rows = mutableListOf<Map<String, String>>()
        var feedback by remember { mutableStateOf("") }
        fields["feedback"] = feedback
        fun option(key: String, action: (String) -> Unit) {
            actions[key] = { value ->
                if (state.menu && state.changeable && state.turn === turn && state.direct?.snapshot?.get("busy") != "1" &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) action(value)
            }
        }
        option("close") { state.menu = false }
        if (state.guestTurn) {
            option("solo") { state.swap() }
        } else {
            if (coach.available) {
                val paired = (sync == P1Sync.Ok || coach.paired) && sync != P1Sync.Unpaired
                if (paired) fields["paired"] = "1"
                fields["sync"] = when {
                    sync is P1Sync.Pair -> stringResource(Res.string.p1_day_pending) + "  " + sync.code
                    coach.paired && waiting -> stringResource(Res.string.p1_day_offline)
                    sync == P1Sync.Failed || sync == P1Sync.Offline -> stringResource(Res.string.p1_day_error)
                    paired -> stringResource(Res.string.p1_day_synced)
                    else -> ""
                }
                if (syncing) fields["syncing"] = "1" else option("refresh") { refresh(!paired) }
            }
            if (watch) fields["live"] = "1"
            option("live") { setWatch(it == "1") }
            val guest = stringResource(Res.string.p1_day_guest)
            if (state.guest.index == 0) option("duo") {
                state.guestName = it.take(24).trim().ifBlank { guest }
                state.menu = false
            } else option("guest") { state.swap() }
            if (state.owner.index == 0) {
                if (turn.day != null) option("free") { choose(null, null) }
                coach.cachedPlan()?.let { plan ->
                    fields["plan"] = plan.name
                    option("plan") { choose(null, plan) }
                }
                val invalid = stringResource(Res.string.p1_day_invalid)
                option("paste") {
                    val input = clipboard.getText()?.text.orEmpty().trim()
                    val plan = if (input.length in 2..65536) runCatching {
                        Json.decodeFromString<P1Day>(input).takeIf { it.validFor(turn.today) }
                    }.getOrNull() else null
                    if (plan == null) feedback = invalid else choose(null, plan)
                }
                for (routine in routines) rows.add(mapOf("name" to routine.name, "id" to routine.id))
                option("routine") { id -> routines.firstOrNull { it.id == id }?.let { choose(it, null) } }
            }
            val copied = stringResource(Res.string.p1_day_copied)
            coach.latest()?.let { last ->
                option("copy") {
                    clipboard.setText(AnnotatedString(Json.encodeToString(P1DayLog.serializer(), last)))
                    feedback = copied
                }
            }
        }
        native(P1PhonePage(fields, rows, actions), Modifier.fillMaxSize())
        return
    }
    if (state.guestTurn) {
        Caption(stringResource(Res.string.p1_day_guest_hint))
        Action(stringResource(Res.string.p1_day_solo)) { state.swap() }
        return
    }
    if (wrist.enabled) {
        if (wrist.phoneOnly) {
            Title(stringResource(Res.string.p1_phone_enable))
            Caption(stringResource(Res.string.p1_verified))
        } else {
            Title(stringResource(wrist.guide.title))
            Caption(stringResource(wrist.guide.hint))
        }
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
                coach.paired && waiting -> Caption(stringResource(Res.string.p1_day_offline))
                sync == P1Sync.Failed || sync == P1Sync.Offline ->
                    Caption(stringResource(Res.string.p1_day_error), true)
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
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
        if (state.guest.index == 0) {
            OutlinedTextField(guestName, { guestName = it.take(24) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(Res.string.p1_day_guest_name)) }, singleLine = true)
            Action(stringResource(Res.string.p1_day_duo)) {
                state.guestName = guestName.trim().ifBlank { guest }
                state.menu = false
            }
        } else {
            Action(stringResource(Res.string.p1_day_turn, state.guestName)) { state.swap() }
        }
        Detail(stringResource(Res.string.p1_day_guest_hint))
        if (watch && !state.owner.finished) Detail(stringResource(Res.string.p1_day_watch_hint))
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
    if (state.direct == null && state.owner.index == 0 && state.guestName.isEmpty()) {
        Action(stringResource(Res.string.p1_day_remote)) { remote() }
    }
}

private const val CHECK_HOLD_MS = 1_200L

internal fun checkHoldReady(
    elapsed: Long, initial: String, current: String, eligible: Boolean, foreground: Boolean,
) = elapsed >= CHECK_HOLD_MS && initial == current && eligible && foreground

/** Single-touch hold. Recomposition for the same check must not restart the gesture. */
@Composable
private fun PhoneStartHold(wrist: P1Wrist, revision: String, grant: P1PhoneGrant? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val label = if (grant == null) stringResource(Res.string.p1_watch_hold)
        else stringResource(Res.string.p1_phone_hold, grant.kg)
    val confirm = if (grant == null) stringResource(Res.string.p1_watch_confirm)
        else stringResource(Res.string.p1_start_set) + " · " + grant.kg + " " +
            stringResource(Res.string.weight_kg_per_cable)
    val cue = if (grant == null) stringResource(Res.string.p1_watch_phone_check)
        else stringResource(Res.string.p1_verified)
    fun isCurrent(): Boolean = if (grant == null) {
        wrist.checkRevision == revision && wrist.canCheckStart
    } else wrist.phoneGrant() == grant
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
        checkHoldReady(start.elapsedNow().inWholeMilliseconds, revision,
            grant?.revision ?: wrist.checkRevision, isCurrent(),
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) &&
            (if (grant == null) wrist.phoneCheckStart(revision) else wrist.phoneStart(grant))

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
                    if (currentEvent.changes.size != 1 || !isCurrent() ||
                        !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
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
                                    !isCurrent()) break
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
                PhoneStartHold(wrist, revision)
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
