package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.*
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.currentTimeMillis

/** One native owner for a workout. Swift and watchOS use the identical CoreBluetooth engine. */
interface P1PhoneIO {
    fun open(link: P1PhoneLink)
    fun release(link: P1PhoneLink)
    fun command(link: P1PhoneLink, action: String, revision: String, value: String)
}

internal val LocalP1IO = staticCompositionLocalOf<P1PhoneIO?> { null }

class P1PhoneLink internal constructor(
    private val state: P1DailyState, private val io: P1PhoneIO, private val isCurrent: () -> Boolean,
) {
    internal var snapshot by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    private var serial = 0
    private var started: Long? = null
    private var opened = false
    internal fun open() {
        if (opened || !isCurrent() || state.manual || state.failure != null) return
        started = null
        opened = true
        io.open(this)
    }
    internal fun close() {
        if (!opened) return
        opened = false
        io.release(this)
        snapshot = emptyMap()
        state.disconnected()
    }
    internal fun issue(action: String, revision: String = "", value: String = "") {
        if (!opened) return
        if (action == "stop" || action == "idle" && state.uncertain && isCurrent() ||
            isCurrent() && state.changeable && !state.manual && !state.menu &&
            !state.turn.finished && state.turn.next?.bodyweight != true &&
            state.turn.remaining(currentTimeMillis()) == 0 && revision == snapshot["revision"] &&
            snapshot[action] == "1") io.command(this, action, revision, value)
    }
    private fun load(data: Map<String, String>): P1ObservedLoad? {
        val mode = InnodigymP1Mode.entries.firstOrNull { it.name == data["mode"] } ?: return null
        val kg = data["kg"]?.toIntOrNull()?.takeIf { it in 1..75 } ?: return null
        return P1ObservedLoad(mode, kg)
    }
    fun report(data: Map<String, String>) {
        if (!opened) return
        snapshot = data
        state.linked = data["linked"] == "1"
        state.idle = data["idle"] == "1"
        state.load = load(data)
        if (data["uncertain"] == "1") state.uncertain = true
        if (data["failed"] == "1") state.failure = InnodigymP1DiagnosticResult.ReadFailed
        if (!state.idle) state.menu = false
        if (data["running"] == "1") {
            val count = data["count"]?.toIntOrNull() ?: 0
            val previous = state.active
            if (previous == null) started = currentTimeMillis()
            if (previous == null) serial++
            state.active = P1ObservedSet(serial, state.load,
                previous?.started ?: currentTimeMillis(), first = count, second = count)
        } else state.active = null
    }

    // Transferred once after late counters have settled. No automatic logging.
    fun review(data: Map<String, String>): Boolean {
        if (!opened) return false
        if (state.review != null || state.pending != null || state.turn.finished || state.turn.next?.bodyweight == true) {
            state.missed = true
            return true
        }
        val end = data["end"]?.toLongOrNull() ?: return false
        val count = data["count"]?.toIntOrNull() ?: 0
        val duration = started?.let { (end - it).coerceAtLeast(0) } ?: 0L
        started = null
        state.active = null
        serial++
        state.review = P1Check(end, duration, P1ObservedSet(serial, load(data), end - duration, end,
            count, count, valid = data["provisional"] != "1", settled = true))
        return true
    }
}
