package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.domain.model.currentTimeMillis

// SwiftUI receives the current page and its permitted actions. Never transfer
// credentials, command queues or writable machine state to the renderer.
class P1PhonePage internal constructor(
    val fields: Map<String, String>,
    val schedule: List<Map<String, String>> = emptyList(),
    private val actions: Map<String, (String) -> Unit>,
) {
    fun allows(action: String) = actions.containsKey(action)
    fun send(action: String, value: String) { actions[action]?.invoke(value) }
}

internal val LocalP1Phone = staticCompositionLocalOf<(@Composable (P1PhonePage, Modifier) -> Unit)?> { null }

internal fun P1Prescription.presentation() = buildMap {
    put("exercise", exercise)
    reps?.let { put("goal", it.toString()) }
    kg?.let { put("target", it.toString()) }
    rir?.let { put("rir", it) }
    if (warmup) put("warmup", "1")
    if (bodyweight) put("body", "1")
    put("setup", setup)
    put("rest", rest.toString())
}

internal fun phoneHome(daily: P1HomePlan?, connect: () -> Unit, library: () -> Unit) =
    P1PhonePage(buildMap {
        put("page", "home")
        if (daily != null) {
            put("name", daily.plan.name)
            put("index", daily.index.toString())
            putAll(daily.next.presentation())
        }
    }, daily?.plan?.sets?.map { it.presentation() }.orEmpty(),
        mapOf("connect" to { connect() }, "library" to { library() }))

@Composable
internal fun NativeP1Session(
    render: @Composable (P1PhonePage, Modifier) -> Unit,
    page: String, state: P1DailyState, wrist: P1Wrist, seconds: Int, canClose: Boolean,
    onDismiss: () -> Unit, onRetry: () -> Unit, onSave: (String) -> Unit,
    onFinish: () -> Unit, onControl: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val turn = state.turn
    val index = turn.index
    val next = turn.next
    val review = state.review
    val load = if (page == "active") state.active?.load else state.load
    val actions = mutableMapOf<String, (String) -> Unit>()
    val fields = mutableMapOf(
        "page" to page, "name" to turn.log.name, "index" to index.toString(),
        "total" to (turn.day?.sets?.size ?: 0).toString(),
    )
    if (next != null) fields.putAll(next.presentation())
    if (state.linked) fields["linked"] = "1"
    if (state.manual) fields["manual"] = "1"
    if (state.guestName.isNotEmpty()) fields["person"] = if (state.guestTurn) state.guestName else "Tu"
    if (state.missed) fields["missed"] = "1"
    if (wrist.stopAvailable) actions["stop"] = { wrist.stop() }
    fun current() = state.turn === turn && turn.index == index && state.review === review &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun idle() = current() && state.changeable && !wrist.inFlight && !state.menu
    if (canClose) actions["close"] = { if (current() && !wrist.inFlight && !state.saving &&
        !state.uncertain && state.active == null && state.review == null) onDismiss() }
    if (state.changeable && !wrist.inFlight) actions["options"] = { if (idle()) state.menu = true }
    turn.log.sets.lastOrNull()?.let {
        fields["last"] = listOfNotNull(it.exercise, it.kg?.let { n -> "$n kg/cavo" },
            "${it.reps} rip.", it.rir?.let { r -> "RIR $r" }).joinToString(" · ")
    }
    when (page) {
        "lost" -> actions["idle"] = {
            if (current() && state.uncertain) {
                state.uncertain = false
                if (!state.manual) onRetry()
            }
        }
        "failed" -> {
            actions["retry"] = { if (current() && state.failure != null) onRetry() }
            actions["manual"] = { if (current() && state.failure != null) state.manual = true }
        }
        "active" -> state.active?.reps?.let { fields["count"] = it.toString() }
        "confirm" -> if (review != null) {
            fields["count"] = review.count
            fields["weight"] = review.weight
            if (review.bodyweight) fields["body"] = "1"
            if (review.settling) fields["settling"] = "1"
            if (review.queued != null) fields["queued"] = review.queued.orEmpty()
            fun editable() = current() && state.safe && state.pending == null && !state.saving
            when {
                state.saving -> fields["saving"] = "1"
                state.pending != null -> actions["retrySave"] = {
                    if (current() && state.pending != null && !state.saving) onSave("")
                }
                else -> {
                    actions["count"] = { if (editable()) review.setReps(it) }
                    if (review.load == null && !review.bodyweight) actions["weight"] = {
                        if (editable()) review.setKg(it)
                    }
                    val shown = review.count
                    val shownKg = review.kg
                    if (review.ready) actions["save"] = {
                        if (editable() && shown == review.count && shownKg == review.kg &&
                            it in listOf("", "0", "1", "2", "3", "4+")) review.choose(it)?.let(onSave)
                    }
                    if (!review.settling) actions["discard"] = {
                        if (editable() && !review.settling) state.review = null
                    }
                }
            }
        }
    }
    val observed = if (page == "confirm") review?.load else load
    if (observed != null && (page == "active" || page == "confirm" ||
            page == "next" && !state.manual && next?.bodyweight != true)) {
        fields["kg"] = observed.kg.toString()
        fields["mode"] = observed.mode.label()
    }
    if (page in listOf("rest", "next", "complete")) {
        if (state.guestName.isNotEmpty()) {
            val other = if (state.guestTurn) state.owner else state.guest
            fields["other"] = if (state.guestTurn) "Tu" else state.guestName
            fields["otherRest"] = other.remaining(currentTimeMillis()).toString()
            actions["swap"] = { if (idle()) state.swap() }
        }
        if (index > 0 && !state.guestTurn && !turn.log.complete)
            actions["finish"] = { if (idle()) onFinish() }
        if (!turn.finished) {
            actions["record"] = { if (idle()) state.manualEntry(currentTimeMillis()) }
            if (state.manual) actions["retry"] = { if (idle()) onRetry() }
        }
        if (page == "rest") {
            fields["seconds"] = seconds.toString()
            fields["duration"] = ((turn.until - (turn.log.sets.lastOrNull()?.endedAtMs ?: turn.until)) / 1000).toString()
            actions["skip"] = { if (idle()) turn.until = 0L }
            actions["extend"] = { if (idle() && turn.remaining(currentTimeMillis()) > 0) turn.until += 15_000 }
        }
        if (page == "next" && !state.manual && next?.bodyweight != true) {
            if (load == null || next?.kg != null && next.kg != load.kg) fields["mismatch"] = "1"
            val grant = wrist.phoneGrant()
            if (grant != null) {
                fields["revision"] = grant.revision
                if (grant.target == null || grant.target != grant.kg) actions["apply"] = { input ->
                    input.toIntOrNull()?.let { kg -> if (idle()) wrist.phoneLoad(grant, kg) }
                }
                if (grant.target == null || grant.target == grant.kg) actions["play"] = {
                    if (idle()) wrist.phoneStart(grant)
                }
            } else if (!wrist.enabled && wrist.targetSupported && state.guestName.isEmpty() &&
                load?.mode == InnodigymP1Mode.Standard && load.mode.supportsKg(load.kg)) {
                actions["enable"] = { if (idle() && !wrist.enabled && load == state.load) onControl() }
            } else if (wrist.enabled) fields["control"] = if (wrist.phoneOnly) "phone" else "watch"
        }
    }
    render(P1PhonePage(fields, actions = actions), Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding())
}
