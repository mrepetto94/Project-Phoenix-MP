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
    val manualLoad: String = "",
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

/** Ephemeral and tied to a single screen, reading and set. Never serialized to a peer. */
internal data class P1PhoneGrant(
    val revision: String, val log: String, val index: Int, val kg: Int, val target: Int?,
)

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
    var phoneOnly by mutableStateOf(false)
        private set
    private var phoneRevision by mutableStateOf(generateUUID())
    var armed by mutableStateOf(false)
        private set
    var probe by mutableStateOf(P1WorkoutState(null, clock = clock, now = now))
        private set
    var machine by mutableStateOf<InnodigymP1ControlState?>(null)
        private set
    var pending by mutableStateOf<InnodigymP1Action?>(null)
        private set
    private var manualCheckStop = false
    private var checkAttempt = 0L
    private var requestedCheck by mutableStateOf(false)
    var checkRevision by mutableStateOf(generateUUID())
        private set
    private var ownerCurrent: () -> Boolean = { false }
    var retained = false
        private set

    // The Watch can be asleep during an iOS lifecycle transition. Reachability
    // is checked separately on *every* request and again just before writing.
    val backgroundEligible get() = !phoneOnly && enabled && armed && commands != null && ownerCurrent() &&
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
    val targetSupported get() = day.owner.next?.kg?.let { InnodigymP1Mode.Standard.supportsKg(it) } ?: true

    fun enable(onPhone: Boolean = false) {
        if (enabled || !targetSupported || !day.changeable || day.manual || day.guestTurn || day.guestName.isNotEmpty() ||
            day.turn.finished || day.turn.next?.bodyweight == true) return
        if (onPhone && (day.failure != null || day.turn.remaining(now()) > 0)) return
        day.menu = false
        phoneOnly = onPhone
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
        manualCheckStop = false
        requestedCheck = false
        checkAttempt++
        checkRevision = generateUUID()
        enabled = false
        phoneOnly = false
        phoneRevision = generateUUID()
        machine = null
        pending = null
        armed = false
        sampleTime = null
        probe.disconnect()
    }

    private val checkKg: Int? get() {
        val m = machine ?: return null
        if (!preflight || !m.canStart && !m.runningConfirmed) return null
        val kg = m.telemetry.loadFieldsRaw.firstOrNull()?.div(10) ?: return null
        if (kg !in 2..10 || m.telemetry.modeRaw != InnodigymP1Mode.Standard.code ||
            m.telemetry.secondModeRaw != InnodigymP1Mode.Standard.code ||
            m.telemetry.loadFieldsRaw.take(2) != listOf(kg * 10, kg * 10)) return null
        return kg
    }

    private val checkSession get() = preflight && commands != null && !retained && ownerCurrent() &&
        !day.uncertain && day.failure == null && !day.menu && !day.manual &&
        !day.guestTurn && day.guestName.isEmpty() && !day.owner.finished &&
        day.owner.next?.bodyweight != true && day.owner.remaining(now()) == 0 &&
        day.active == null && day.review == null && !day.saving && day.pending == null
    private val readyForCheck get() = checkSession && fresh && probe.ready && probe.checking && !inFlight
    val canCheckLoad get() = readyForCheck && machine?.setArmed == false && (checkKg ?: 0) in 3..10
    val canCheckStart get() = readyForCheck && checkKg == 2
    val checkRunning get() = requestedCheck && checkSession && fresh && probe.physicalReady &&
        machine?.runningConfirmed == true && checkKg == 2

    fun stop(): Boolean = requestStop(checkRunning)

    private fun requestStop(provesCheck: Boolean): Boolean {
        val sink = commands ?: return false
        if (!stopAvailable && !trialActive) return false
        if (machine?.stopping == true) return true
        invalidate()
        // Revoke any paced write before unblocking the radio coroutine. A
        // second or stale Stop may still release, never upgrade the proof.
        checkAttempt++
        if (requestedCheck) {
            manualCheckStop = provesCheck
            requestedCheck = false
        }
        if (!sink.trySend(InnodigymP1Action.Stop).isSuccess) {
            manualCheckStop = false
            return false
        }
        if (armed) pending = InnodigymP1Action.Stop
        return true
    }

    fun phoneCheckLoad(revision: String) =
        revision == checkRevision && requestCheck(start = false, native = false)
    fun phoneCheckStart(revision: String) =
        revision == checkRevision && requestCheck(start = true, native = false)

    // Holding the explicitly labelled control confirms physical Stop access
    // for this attempt only. No tap, sync, timeout or idle ACK can arm a set.
    private fun requestCheck(start: Boolean, native: Boolean, budgetMs: Long = 1400L): Boolean {
        if (if (start) !canCheckStart else !canCheckLoad) return false
        val sink = commands ?: return false
        val kg = checkKg ?: return false
        val accepted = clock.markNow()
        val turn = day.owner
        val index = turn.index
        val link = nativeGeneration
        val attempt = ++checkAttempt
        val valid = {
            checkAttempt == attempt && commands === sink && checkSession &&
                day.owner === turn && turn.index == index &&
                (!native || link == nativeGeneration && nativeConnected) &&
                accepted.elapsedNow().inWholeMilliseconds in 0L until budgetMs
        }
        val action = if (start) InnodigymP1Action.StartAt(20, valid = valid)
            else InnodigymP1Action.Configure(InnodigymP1Mode.Standard, 20, valid,
                previousDeciKg = kg * 10, checkOnly = true)
        manualCheckStop = false
        probe.physicalReady = start
        requestedCheck = start
        var queued = false
        probe.issue(action) {
            queued = sink.trySend(it).isSuccess
            queued
        }
        if (!queued) {
            requestedCheck = false
            probe.physicalReady = false
            return false
        }
        checkRevision = generateUUID()
        invalidate()
        return true
    }

    fun observe(value: InnodigymP1ControlState): Boolean {
        if (!enabled || commands == null) return false
        val previousKg = checkKg
        val previousReady = preflight && probe.ready && fresh
        if (phoneOnly && armed && (!fresh || machine?.let {
                it.canStartSet != value.canStartSet ||
                    it.telemetry.loadFieldsRaw.take(2) != value.telemetry.loadFieldsRaw.take(2)
            } != false)) phoneRevision = generateUUID()
        machine = value
        sampleTime = clock.markNow()
        if (!armed) {
            probe.observe(value)
            if (previousKg != checkKg || previousReady != probe.ready) checkRevision = generateUUID()
            val verified = manualCheckStop && probe.physicalReady && value.canStartSet &&
                !probe.checking && checkKg == 2 && checkSession
            if (!value.mayBeRunning && !value.stopping && (value.processed is InnodigymP1Action.StartAt ||
                    value.processed == InnodigymP1Action.Stop)) {
                requestedCheck = false
                manualCheckStop = false
                probe.physicalReady = false
            }
            if (!probe.checking && probe.ready && !verified) probe.checkStop(2)
            if (!verified) return false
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

    // Enabling control opens the short check without issuing a BLE command.
    // Re-evaluate on receipt: the athlete or the machine may have moved.
    private val canEnable get() = targetSupported && !enabled && commands == null && day.changeable &&
        !day.menu && !day.manual && !day.guestTurn && day.guestName.isEmpty() &&
        !day.owner.finished && day.owner.next?.bodyweight != true && day.failure == null &&
        day.owner.remaining(now()) == 0 && nativeConnected

    private val mayControl: Boolean get() {
        val m = machine ?: return false
        val data = day.load ?: return false
        return targetSupported && armed && enabled && fresh && !inFlight && day.changeable && !day.menu &&
            !day.guestTurn && day.guestName.isEmpty() && !day.manual && !day.turn.finished &&
            day.turn.next?.bodyweight != true && day.turn.remaining(now()) == 0 && m.canStartSet &&
            data.mode == InnodigymP1Mode.Standard && data.mode.supportsKg(data.kg) &&
            m.telemetry.loadFieldsRaw.take(2) == listOf(data.kg * 10, data.kg * 10)
    }
    fun phoneGrant(): P1PhoneGrant? {
        if (!phoneOnly || retained || !mayControl || !ownerCurrent() || day.uncertain ||
            day.failure != null || commands == null) return null
        return P1PhoneGrant(phoneRevision, day.owner.log.id, day.owner.index,
            day.load?.kg ?: return null, day.owner.next?.kg)
    }

    fun phoneLoad(grant: P1PhoneGrant, kg: Int): Boolean {
        if (grant != phoneGrant() || !InnodigymP1Mode.Standard.supportsKg(kg) || grant.kg == kg ||
            grant.target != null && grant.target != kg) return false
        return issueSetCommand(kg, start = false, native = false, budgetMs = 1400L)
    }

    fun phoneStart(grant: P1PhoneGrant): Boolean {
        if (grant != phoneGrant() || grant.target != null && grant.target != grant.kg) return false
        return issueSetCommand(grant.kg, start = true, native = false, budgetMs = 1400L)
    }

    private val canReview get() = day.review?.let {
        day.safe && !day.saving && day.pending == null && !it.settling &&
            (it.bodyweight || it.kg != null) && !day.menu
    } == true
    private val canRetrySave get() = day.pending?.let { draft ->
        day.safe && !day.saving && !day.menu && !day.guestTurn && !preflight && !inFlight &&
            !day.owner.finished && draft.observed != null && draft.group == day.owner.log
    } == true
    private fun phase(): String = when {
        day.guestTurn -> "offline"
        day.uncertain || day.failure != null && !day.manual -> "warning"
        stopAvailable || day.active != null -> "active"
        canRetrySave -> "retrySave"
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
            canEnable, preflight, checkKg, canCheckLoad, canCheckStart, checkRunning, mayControl, canReview,
            day.pending?.sessionId)
        if (lastShape != shape || prepared?.elapsedNow()?.inWholeMilliseconds?.let { it !in 0..7999 } == true) {
            invalidate()
            lastShape = shape
        }
    }
    fun snapshot(labels: P1WristLabels): WristMessage {
        if (phoneOnly) return if (stopAvailable)
            mapOf("phase" to "active", "token" to token, "canStop" to "1")
        else mapOf("phase" to "offline")
        refresh()
        val phase = phase()
        if (phase == "offline") return mapOf("phase" to phase)
        val target = day.owner.next
        val load = when {
            preflight -> checkKg
            target?.bodyweight == true -> null
            day.review != null -> day.review?.kg
            else -> day.load?.kg
        }
        val canStart = mayControl && (target?.kg == null || target.kg == load)
        val hint = when {
            phase == "warning" -> labels.physical
            preflight -> labels.check
            (phase == "idle" || phase == "rest") && !targetSupported -> labels.manualLoad
            phase == "idle" && canEnable -> labels.enable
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
            "canCheckLoad" to bit(canCheckLoad), "canCheckStart" to bit(canCheckStart),
            "checkRunning" to bit(checkRunning),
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
        if (action == "stop") {
            // Stop is always available. Only the native bridge can attest a
            // fresh tap against this exact, already running check.
            refresh()
            val verifiedPress = !phoneOnly && checkRunning && nativeConnected && message.size == 6 &&
                message["origin"] == "native" && message["verifiedPress"] == "1" &&
                !message["heartbeat"].isNullOrBlank() && message["token"] == token
            return requestStop(verifiedPress)
        }
        if (phoneOnly) return false
        // Swift sets the origin after validating the external fields. A Live
        // Activity uses a two-step start and needs no WatchConnectivity session.
        val native = when (message["origin"]) {
            "native" -> true
            "live" -> false
            else -> return false
        }
        if (retained && (!native || !backgroundEligible)) return false
        if (native && (!nativeConnected || message["heartbeat"].isNullOrBlank())) return false
        // The phone bridge deducts transit time before forwarding a motor
        // request. The paced BLE writer must share the same short deadline.
        val budgetMs = if (native && (action == "checkStart" || action == "checkLoad" ||
                action == "load" || action == "start")) {
            message["budgetMs"]?.toLongOrNull()?.takeIf { it in 1L..1400L } ?: return false
        } else 1400L
        refresh()
        if (message["token"] != token || day.menu || day.uncertain) return false
        when (action) {
            "checkLoad", "checkStart" -> {
                if (!native || message.size != 6 || phase() != "busy") return false
                return requestCheck(start = action == "checkStart", native = true, budgetMs = budgetMs)
            }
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
            "retrySave" -> {
                if (!native || message.size != 5 || phase() != "retrySave") return false
                // Retry the phone's frozen draft, including the same set and session IDs.
                val recorded = day.pending?.observed ?: return false
                save(recorded.rir.orEmpty())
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
                return issueSetCommand(kg, action != "load", native, budgetMs)
            }
            else -> return false
        }
        invalidate()
        return true
    }

    // Both surfaces use the same paced BLE writer, fresh read and preemptive Stop.
    // Only the native bridge needs a still-reachable watch. A direct iPhone
    // request is bound to its foreground owner and cannot survive a pause.
    private fun issueSetCommand(kg: Int, start: Boolean, native: Boolean, budgetMs: Long): Boolean {
        val sink = commands ?: return false
        val accepted = clock.markNow()
        val session = day.owner
        val index = session.index
        val local = phoneOnly
        val generation = nativeGeneration
        val lifecycle = lifecycleGeneration
        val valid = {
            lifecycle == lifecycleGeneration && ownerCurrent() && phoneOnly == local &&
                (!local || (!retained && !day.manual && day.failure == null && !day.saving &&
                    day.review == null && day.pending == null && !session.finished &&
                    session.remaining(now()) == 0 && session.next?.bodyweight != true)) &&
                (!native || (nativeConnected && generation == nativeGeneration)) &&
                (!retained || native && backgroundEligible) &&
                commands === sink && enabled && armed && !day.guestTurn && day.guestName.isEmpty() &&
                !day.uncertain && !day.menu && day.owner === session && session.index == index &&
                pending != InnodigymP1Action.Stop && accepted.elapsedNow().inWholeMilliseconds in 0L until budgetMs
        }
        val request = if (start) InnodigymP1Action.StartSet(kg * 10, true, valid)
            else InnodigymP1Action.Configure(InnodigymP1Mode.Standard, kg * 10, valid,
                previousDeciKg = (day.load?.kg ?: return false) * 10)
        if (!sink.trySend(request).isSuccess) return false
        pending = request
        if (phoneOnly) phoneRevision = generateUUID()
        invalidate()
        return true
    }
}
