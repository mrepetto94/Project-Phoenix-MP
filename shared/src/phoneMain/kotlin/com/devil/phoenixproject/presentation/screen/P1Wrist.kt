package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.*
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.currentTimeMillis
import com.devil.phoenixproject.domain.model.generateUUID
import kotlin.time.TimeSource
import kotlinx.coroutines.channels.Channel

internal typealias WristMessage = Map<String, String>

internal expect fun observeP1Wrist(
    onCommand: (WristMessage) -> Boolean, onStatus: (WristMessage) -> Unit, onRefresh: () -> Unit,
): () -> Unit
internal expect fun publishP1Wrist(message: WristMessage)

internal data class P1WristLabels(
    val free: String, val unit: String, val enable: String, val check: String, val physical: String,
) {
    // A locked phone can receive a sync before Compose renders the next set.
    // Keep localized constants, never the last frame's prescription.
    fun target(owner: P1Turn): String {
        val next = owner.next
        return listOfNotNull(
            owner.day?.let { "${(owner.index + 1).coerceAtMost(it.sets.size)}/${it.sets.size}" },
            next?.kg?.let { "$it $unit" },
            next?.reps?.let { "× $it" }, next?.rir?.let { "RIR $it" },
        ).joinToString(" · ")
    }
}

/** The phone is authoritative. A Watch request is valid only for the specific
 * current set and machine readback. No persistent queue contains an action. */
internal class P1Wrist(
    val day: P1DailyState,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val now: () -> Long = ::currentTimeMillis,
) {
    // Capture the connection, not just its latest reachability. An immediate
    // reconnect must not resurrect a native request during the BLE pacing delay.
    private var linkStatus by mutableStateOf<WristMessage>(emptyMap())
    private var nativeGeneration = 0L
    private var lifecycleGeneration = 0L
    private val nativeConnected get() = linkStatus["paired"] == "1" &&
        linkStatus["installed"] == "1" && linkStatus["reachable"] == "1"
    var status: WristMessage
        get() = linkStatus
        set(value) {
            val wasConnected = nativeConnected
            linkStatus = value
            if (wasConnected && !nativeConnected) nativeGeneration++
        }
    var enabled by mutableStateOf(false)
        private set
    var armed by mutableStateOf(false)
        private set
    var probe by mutableStateOf(P1WorkoutState(null, clock = clock, now = now))
        private set
    var machine by mutableStateOf<InnodigymP1ControlState?>(null)
        private set
    var pending by mutableStateOf<InnodigymP1Action?>(null)
        private set
    private var phoneStop = false
    private var ownerCurrent: () -> Boolean = { false }
    var retained = false
        private set

    // The Watch can be asleep during an iOS lifecycle transition. Reachability
    // is checked separately on *every* request and again just before writing.
    val backgroundEligible get() = enabled && armed && commands != null && ownerCurrent() &&
        day.linked && !day.manual && !day.uncertain && !day.guestTurn && day.guestName.isEmpty() &&
        day.failure == null && status["paired"] == "1" && status["installed"] == "1"

    fun pauseForWatch(): Boolean {
        if (!backgroundEligible || !fresh) return false
        retained = true
        lifecycleGeneration++
        invalidate()
        return true
    }

    fun resumeOnPhone(): Boolean {
        if (!retained) return true
        if (!backgroundEligible || !fresh) return false
        retained = false
        lifecycleGeneration++
        invalidate()
        return true
    }

    private var commands: Channel<InnodigymP1Action>? = null
    private var sampleTime: kotlin.time.TimeMark? = null
    private var prepared: kotlin.time.TimeMark? = null
    private var lastShape: List<Any?>? = null
    private var token = generateUUID()
    private val used = linkedSetOf<String>()
    val stopAvailable get() = enabled && (machine?.mayBeRunning == true ||
        pending is InnodigymP1Action.StartSet || pending == InnodigymP1Action.Stop || trialActive ||
        machine?.runningConfirmed == true || machine?.stopping == true)
    val inFlight get() = stopAvailable || pending != null || (preflight && probe.pending != null)
    val preflight get() = enabled && !armed
    val trialActive get() = preflight && (probe.active || probe.pending is InnodigymP1Action.StartAt)

    fun enable() {
        if (!day.changeable || day.manual || day.guestTurn || day.guestName.isNotEmpty() || day.turn.finished || day.turn.next?.bodyweight == true) return
        day.menu = false
        enabled = true
    }

    fun begin(currentOwner: () -> Boolean = { true }): Channel<InnodigymP1Action> {
        check(enabled && commands == null)
        ownerCurrent = currentOwner
        probe = P1WorkoutState(null, clock = clock, now = now)
        return Channel<InnodigymP1Action>(Channel.CONFLATED).also { commands = it }
    }
    fun invalidate() {
        prepared = null
        lastShape = null
        token = generateUUID()
    }

    fun close() {
        if (stopAvailable || trialActive) day.uncertain = true
        invalidate()
        commands?.cancel()
        commands = null
        retained = false
        ownerCurrent = { false }
        phoneStop = false
        enabled = false
        machine = null
        pending = null
        armed = false
        sampleTime = null
        probe.disconnect()
    }

    fun stop(fromPhone: Boolean = true): Boolean {
        val sink = commands ?: return false
        if (!stopAvailable && !trialActive) return false
        if (machine?.stopping == true) return true
        invalidate()
        if (!sink.trySend(InnodigymP1Action.Stop).isSuccess) return false
        if (armed) pending = InnodigymP1Action.Stop
        else if (fromPhone && machine?.runningConfirmed == true) phoneStop = true
        return true
    }

    /** The only way to arm is a phone-local trial and an acknowledged, manually
     * requested Stop in this very connection. Trial reps never enter the log. */
    fun trial(action: InnodigymP1Action) {
        if (!preflight || day.uncertain || !fresh) return
        if (action is InnodigymP1Action.StartAt) phoneStop = false
        probe.issue(action) { commands?.trySend(it)?.isSuccess == true }
    }
    fun observe(value: InnodigymP1ControlState): Boolean {
        if (!enabled || commands == null) return false
        machine = value
        sampleTime = clock.markNow()
        if (!armed) {
            probe.observe(value)
            val verified = phoneStop && value.setArmed && probe.physicalReady
            if (!probe.checking && probe.ready && !verified) probe.checkStop(2)
            if (!verified || !value.canStartSet || probe.checking) return false
            armed = true
            invalidate()
        }
        // A Stop preempting a start can finish as an interrupted StartSet.
        // Never treat the write acknowledgement alone as an idle report.
        if (pending == InnodigymP1Action.Stop) {
            if (value.canConfigure && (value.processed == InnodigymP1Action.Stop ||
                    value.processed is InnodigymP1Action.StartSet)) pending = null
        } else if (pending == value.processed ||
            (pending is InnodigymP1Action.StartSet && value.mayBeRunning)) pending = null
        return true
    }
    private val fresh get() = sampleTime?.elapsedNow()?.inWholeMilliseconds?.let { it in 0..1300 } == true

    // Only navigation can be requested before an acknowledged physical stop.
    // Re-evaluate on receipt: the athlete or the machine may have moved.
    private val canEnable get() = !enabled && commands == null && day.changeable &&
        !day.menu && !day.manual && !day.guestTurn && day.guestName.isEmpty() &&
        !day.owner.finished && day.owner.next?.bodyweight != true && day.failure == null &&
        day.owner.remaining(now()) == 0 && nativeConnected

    private val mayControl: Boolean get() {
        val m = machine ?: return false
        val data = day.load ?: return false
        return armed && enabled && fresh && !inFlight && day.changeable && !day.menu &&
            !day.guestTurn && day.guestName.isEmpty() && !day.manual && !day.turn.finished &&
            day.turn.next?.bodyweight != true && day.turn.remaining(now()) == 0 && m.canStartSet &&
            data.mode == InnodigymP1Mode.Standard && data.mode.supportsKg(data.kg) &&
            m.telemetry.loadFieldsRaw.take(2) == listOf(data.kg * 10, data.kg * 10)
    }
    private val canReview get() = day.review?.let {
        day.safe && !day.saving && day.pending == null && !it.settling &&
            (it.bodyweight || it.kg != null) && !day.menu
    } == true
    private fun phase(): String = when {
        day.guestTurn -> "offline"
        day.uncertain || day.failure != null && !day.manual -> "warning"
        stopAvailable || day.active != null -> "active"
        preflight || day.menu || inFlight || !day.safe || day.saving || day.pending != null -> "busy"
        day.review != null -> "review"
        day.owner.finished -> "done"
        day.owner.remaining(now()) > 0 -> "rest"
        else -> "idle"
    }
    private fun refresh() {
        val shape = listOf(day.owner.log.id, day.owner.index, day.owner.until, day.guestTurn,
            day.guestName, day.menu, day.manual, phase(), day.load, day.review, day.review?.count,
            day.review?.kg, day.review?.settling, day.review?.queued, day.active?.serial,
            canEnable, preflight, mayControl, canReview)
        if (lastShape != shape || prepared?.elapsedNow()?.inWholeMilliseconds?.let { it !in 0..7999 } == true) {
            invalidate()
            lastShape = shape
        }
    }
    fun snapshot(labels: P1WristLabels): WristMessage {
        refresh()
        val phase = phase()
        if (phase == "offline") return mapOf("phase" to phase)
        val target = day.owner.next
        val load = when {
            target?.bodyweight == true -> null
            day.review != null -> day.review?.kg
            else -> day.load?.kg
        }
        val canStart = mayControl && (target?.kg == null || target.kg == load)
        val hint = when {
            phase == "warning" -> labels.physical
            preflight -> labels.check
            phase == "idle" && !enabled && !day.manual && target?.bodyweight != true -> labels.enable
            else -> ""
        }
        fun bit(v: Boolean) = if (v) "1" else "0"
        return mapOf(
            "phase" to phase, "token" to token, "exercise" to (target?.exercise ?: labels.free),
            "target" to labels.target(day.owner),
            "kg" to (load?.toString() ?: ""), "min" to "2", "max" to "10",
            "reps" to ((day.review?.reps ?: day.active?.reps)?.toString() ?: ""),
            "restEnd" to (if (phase == "rest") day.owner.until else 0L).toString(),
            "backgroundEligible" to bit(backgroundEligible),
            "canEnable" to bit(canEnable), "preflight" to bit(preflight),
            "armed" to bit(enabled && armed), "canLoad" to bit(mayControl), "canStart" to bit(canStart),
            "canConfirm" to bit(canStart && prepared != null), "canStop" to bit(stopAvailable),
            "canSave" to bit(canReview), "hint" to hint,
        )
    }

    fun receive(message: WristMessage, save: (String) -> Unit): Boolean {
        val id = message["id"]?.takeIf { it.length in 1..80 } ?: return false
        if (!used.add(id)) return false
        if (used.size > 128) used.remove(used.first())
        val action = message["action"] ?: return false
        if (day.guestTurn) return false
        if (action == "stop") return stop(fromPhone = false)
        // Swift sets the origin after validating the external fields. A Live
        // Activity uses a two-step start and needs no WatchConnectivity session.
        val native = when (message["origin"]) {
            "native" -> true
            "live" -> false
            else -> return false
        }
        if (retained && (!native || !backgroundEligible)) return false
        if (native && (!nativeConnected || message["heartbeat"].isNullOrBlank())) return false
        refresh()
        if (message["token"] != token || day.menu || day.uncertain) return false
        when (action) {
            "enable" -> {
                // Four authenticated fields plus the origin stamped by the phone.
                if (!native || message.size != 5 || !canEnable || phase() != "idle") return false
                enable()
                if (!preflight) return false
            }
            "skip" -> {
                if (phase() != "rest") return false
                day.owner.until = 0
            }
            "save" -> {
                val review = day.review ?: return false
                val reps = message["reps"]?.toIntOrNull()?.takeIf { it in 1..999 } ?: return false
                val rir = message["rir"]?.takeIf { it in setOf("0", "1", "2", "3", "4+", "") } ?: return false
                if (phase() != "review" || !canReview) return false
                review.setReps(reps.toString())
                save(rir)
            }
            "load", "start", "prepare", "confirm" -> {
                if (native != (action == "load" || action == "start")) return false
                if (!mayControl) return false
                val kg = message["kg"]?.toIntOrNull()?.takeIf { it in 2..10 } ?: return false
                if (action != "load" && (kg != day.load?.kg ||
                    day.owner.next?.kg?.let { it != kg } == true)) return false
                if (action == "prepare") {
                    if (prepared != null) return false
                    prepared = clock.markNow()
                    token = generateUUID()
                    return true
                }
                if (action == "confirm" && prepared == null) return false
                if (action == "start" && prepared != null) return false
                val start = action != "load"
                val sink = commands ?: return false
                val accepted = clock.markNow()
                val session = day.owner
                val index = session.index
                val generation = nativeGeneration
                val lifecycle = lifecycleGeneration
                val valid = {
                    lifecycle == lifecycleGeneration && ownerCurrent() &&
                        (!native || (nativeConnected && generation == nativeGeneration)) &&
                        (!retained || native && backgroundEligible) &&
                        commands === sink && enabled && armed && !day.guestTurn && day.guestName.isEmpty() &&
                        !day.uncertain && !day.menu && day.owner === session && session.index == index &&
                        pending != InnodigymP1Action.Stop && accepted.elapsedNow().inWholeMilliseconds in 0..1400
                }
                val request = if (start) InnodigymP1Action.StartSet(kg * 10, true, valid)
                    else InnodigymP1Action.Configure(InnodigymP1Mode.Standard, kg * 10, valid,
                        previousDeciKg = (day.load?.kg ?: return false) * 10)
                if (!sink.trySend(request).isSuccess) return false
                pending = request
            }
            else -> return false
        }
        invalidate()
        return true
    }
}
