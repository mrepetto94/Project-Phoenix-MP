package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1Count
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.data.ble.InnodigymP1Reps
import com.devil.phoenixproject.data.ble.InnodigymP1Routine
import com.devil.phoenixproject.data.ble.P1_SET_LIMIT_SECONDS
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.currentTimeMillis
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// The 13 Dec trace includes 20 kg per cable. A readback may be logged by the
// athlete, but never expands the command range or authorizes motor control.
internal val InnodigymP1ControlState.manualTwentyKg: Boolean
    get() = canConfigure && telemetry.modeRaw == InnodigymP1Mode.Standard.code &&
        telemetry.loadFieldsRaw.take(2) == listOf(200, 200)

internal class P1Review(
    val kg: Int?,
    val mode: InnodigymP1Mode?,
    val durationMs: Long,
    val stopped: TimeMark,
    val endedAt: Long,
    val measured: Boolean,
)

internal data class P1RecoveryClock(
    val since: TimeMark,
    val total: Int,
    val last: P1SetDraft,
) {
    fun left(): Int = (total - since.elapsedNow().inWholeSeconds.toInt()).coerceAtLeast(0)
}

/** Owner of a single workout. Only explicit user gestures emit commands. Timer expiry,
 * a successful write and a navigation change never configure or start the next set. */
internal class P1WorkoutState(
    initialRoutine: Routine?,
    private val freeRestSeconds: Int = 60,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val now: () -> Long = { currentTimeMillis() },
) {
    var routine by mutableStateOf(initialRoutine)
        private set
    var plan by mutableStateOf(routine?.let { InnodigymP1Routine.from(it) })
        private set
    var review by mutableStateOf<P1Review?>(null)
        private set
    var recovery by mutableStateOf<P1RecoveryClock?>(null)
        private set
    var pendingDraft by mutableStateOf<P1SetDraft?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var saved by mutableIntStateOf(0)
        private set
    var machine by mutableStateOf<InnodigymP1ControlState?>(null)
        private set
    var pending by mutableStateOf<InnodigymP1Action?>(null)
        private set
    var count by mutableStateOf<InnodigymP1Count?>(null)
        private set
    var releaseUnconfirmed by mutableStateOf(false)
        private set
    var physicalReady by mutableStateOf(false)
    var checking by mutableStateOf(false)
        private set
    var checkFailed by mutableStateOf(false)
        private set
    var preferredKg by mutableStateOf<Int?>(null)
        private set
    var timerStart by mutableStateOf<TimeMark?>(null)
        private set
    var limit by mutableIntStateOf(0)
        private set
    private var tracker = InnodigymP1Reps(clock)
    private var confirmedStart: TimeMark? = null
    private var starting by mutableStateOf<InnodigymP1Action?>(null)
    val active: Boolean get() = starting != null || machine?.let { it.mayBeRunning || !it.canConfigure } == true
    val ready: Boolean get() = !active && machine?.canConfigure == true && pending == null && count?.settling != true

    private val loadSetup: Boolean get() = ready && !checking && review == null && recovery == null &&
        !saving && (plan == null || plan?.current?.isBodyweight == false)

    fun choose(next: Routine?) {
        if (!ready || checking || review != null || recovery != null || saving || next == routine) return
        routine = next
        plan = next?.let { InnodigymP1Routine.from(it) }
        saved = 0
        preferredKg = null
        count = null
    }

    fun setLoad(mode: InnodigymP1Mode, kg: Int) {
        if (!loadSetup || !mode.supportsKg(kg)) return
        plan = plan?.withOverride(mode, kg)
        preferredKg = if (mode == InnodigymP1Mode.Standard) kg else null
    }

    fun checkStop(kg: Int) {
        if (!loadSetup || !InnodigymP1Mode.Standard.supportsKg(kg)) return
        preferredKg = kg
        checking = true
        physicalReady = false
        checkFailed = false
    }

    fun cancelCheck() {
        if (active || pending != null) return
        checking = false
        physicalReady = false
    }

    fun issue(action: InnodigymP1Action, enqueue: (InnodigymP1Action) -> Boolean) {
        if (releaseUnconfirmed) return
        val state = machine ?: return
        if (action != InnodigymP1Action.Stop) {
            if (!ready || review != null || recovery != null || saving || (plan != null && plan?.current == null)) return
            when (action) {
                is InnodigymP1Action.StartSet -> {
                    if (!loadSetup || !physicalReady || !action.physicalStopVerified || !state.canStartSet ||
                        state.telemetry.loadFieldsRaw[0] != action.expectedRawLoad) return
                }
                is InnodigymP1Action.StartAt -> {
                    if (!checking || !physicalReady || !state.canStart || state.telemetry.loadFieldsRaw[0] != 20 ||
                        action.expectedRawLoad != 20 || action.extended) return
                }
                is InnodigymP1Action.Configure -> if ((!checking && !loadSetup) || checking &&
                    (action.mode != InnodigymP1Mode.Standard || action.rawLoad != 20)) return
                else -> return
            }
        }
        if (!enqueue(action)) return
        pending = action
        if (action is InnodigymP1Action.StartSet || action is InnodigymP1Action.StartAt) {
            starting = action
            confirmedStart = null
            checkFailed = false
            limit = if (action is InnodigymP1Action.StartSet) P1_SET_LIMIT_SECONDS else 10
        }
    }

    fun observe(state: InnodigymP1ControlState) {
        if (releaseUnconfirmed) return
        val wasRunning = machine?.mayBeRunning == true
        val request = starting
        if (state.mayBeRunning && !wasRunning) timerStart = clock.markNow()
        if (request != null && state.runningConfirmed && confirmedStart == null) confirmedStart = clock.markNow()
        count = tracker.update(state)
        machine = state
        if (pending == state.processed || (pending == request && state.mayBeRunning)) pending = null
        if (request != null && !state.mayBeRunning && !state.stopping &&
            (wasRunning || state.processed == request || state.processed == InnodigymP1Action.Stop)
        ) {
            val began = confirmedStart
            // An interrupted start, failed verification or a dropped link never makes a history item.
            if (state.canConfigure && began != null && request is InnodigymP1Action.StartSet) {
                review = P1Review(request.expectedRawLoad / 10, InnodigymP1Mode.Standard,
                    began.elapsedNow().inWholeMilliseconds, clock.markNow(), now(), true)
            } else if (request is InnodigymP1Action.StartAt) {
                checking = !state.setArmed
                checkFailed = checking
            }
            starting = null
            pending = null
            confirmedStart = null
            timerStart = null
        }
    }

    fun disconnect() {
        // A late callback, backgrounding or a second disconnect cannot erase the
        // warning. The user must check the machine and close this workout.
        if (active) releaseUnconfirmed = true
        // Never restore a previous connection's permission to start.
        physicalReady = false
        checking = false
        checkFailed = false
        machine = null
        starting = null
        pending = null
        confirmedStart = null
        timerStart = null
        tracker = InnodigymP1Reps(clock)
        if (count?.settling == true) count = count?.copy(valid = false, settling = false)
        if (review == null) count = null
    }

    fun manualReview() {
        val state = machine ?: return
        if (!ready || checking || review != null || recovery != null || saving || (plan != null && plan?.current == null)) return
        val body = plan?.current?.isBodyweight == true
        val raw = state.telemetry.loadFieldsRaw
        val mode = InnodigymP1Mode.entries.firstOrNull { it.code == state.telemetry.modeRaw }
        if (!body && !state.manualTwentyKg && (mode == null || raw[0] != raw[1] || raw[0] !in mode.observedLoads)) return
        review = P1Review(if (body) null else raw[0] / 10, if (body) null else mode,
            0L, clock.markNow(), now(), false)
    }

    fun discardReview() {
        if (!saving && pendingDraft == null && !active) review = null
    }

    fun prepareSave(reps: Int): P1SetDraft? {
        val result = review ?: return null
        if (active || saving || reps !in 1..999 || (result.measured && count?.settling == true)) return null
        val draft = pendingDraft ?: P1SetDraft(routine, plan?.current, reps, result.kg, result.mode,
            result.durationMs, result.endedAt)
        pendingDraft = draft
        saving = true
        return draft
    }

    fun finishSave(draft: P1SetDraft, success: Boolean) {
        if (!saving || pendingDraft !== draft) return
        saving = false
        if (!success) return
        val result = checkNotNull(review)
        val restSeconds = plan?.current?.restSeconds ?: freeRestSeconds
        val next = plan?.completeSet()?.finishRest()
        saved++
        if (plan == null || next?.current != null) {
            recovery = P1RecoveryClock(result.stopped, restSeconds, draft).takeIf { it.left() > 0 }
        }
        plan = next
        pendingDraft = null
        review = null
        count = null
    }

    fun adjustRest(delta: Int) {
        val rest = recovery ?: return
        val total = (rest.total + delta).coerceAtLeast(0)
        recovery = rest.copy(total = total).takeIf { it.left() > 0 }
    }

    fun finishRest(expected: P1RecoveryClock) {
        if (recovery === expected) recovery = null
    }
}
