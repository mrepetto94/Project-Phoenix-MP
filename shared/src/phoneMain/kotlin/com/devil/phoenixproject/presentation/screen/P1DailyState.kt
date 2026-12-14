package com.devil.phoenixproject.presentation.screen

import androidx.compose.runtime.*
import com.devil.phoenixproject.data.ble.*
import com.devil.phoenixproject.domain.model.Routine
import com.devil.phoenixproject.domain.model.generateUUID

internal class P1Turn(
    val today: String, private val free: String, val defaultRest: Int,
    val routine: Routine? = null, plan: P1Day? = null, previous: P1DayLog? = null,
) {
    private val routineSets = routine?.let { InnodigymP1Routine.from(it).sets }.orEmpty()
    val day = routine?.let {
        P1Day(today, it.id, it.name.take(100), routineSets.map { item ->
            P1Prescription(item.exerciseName.take(100), item.reps,
                item.prescribedKg?.let { kg -> kg.toInt().takeIf { n -> n.toFloat() == kg } },
                item.restSeconds, bodyweight = item.isBodyweight, warmup = item.isWarmup)
        })
    } ?: plan?.takeIf { it.date == today }
    var log by mutableStateOf(previous?.takeIf {
        !it.complete && it.date == today && (day?.matches(it) ?: (it.planId == null))
    } ?: P1DayLog(today, day?.name ?: free, day?.id))
        private set
    val index get() = log.sets.size
    val next get() = day?.sets?.getOrNull(index)
    val routineSet get() = routineSets.getOrNull(index)
    val finished get() = index >= 128 || (day != null && next == null)
    var until by mutableLongStateOf(log.sets.lastOrNull()?.let {
        it.endedAtMs + (day?.sets?.getOrNull(index - 1)?.rest ?: defaultRest) * 1000L
    } ?: 0L)
    fun remaining(now: Long) = ((until - now + 999L) / 1000L).coerceIn(0, 3600).toInt()

    fun projected(result: P1RecordedSet): P1DayLog {
        check(!finished && log.sets.none { it.id == result.id })
        val sets = log.sets + result
        return log.copy(sets = sets, complete = day != null && sets.size == day.sets.size)
    }

    fun append(result: P1RecordedSet) {
        val saved = projected(result)
        until = result.endedAtMs + (next?.rest ?: defaultRest) * 1000L
        log = saved
    }
}

/** An early RIR tap confirms exactly one displayed pair of cable counters.
 * A correction, new set, interruption or gap revokes it before a write. */
internal class P1Check(
    val end: Long, val duration: Long = 0, sample: P1ObservedSet? = null,
    val bodyweight: Boolean = false,
) {
    var observed by mutableStateOf(sample)
        private set
    var edit by mutableStateOf<String?>(null)
        private set
    var weight by mutableStateOf("")
        private set
    var queued by mutableStateOf<String?>(null)
        private set
    val count get() = edit ?: observed?.reps?.toString().orEmpty()
    val load get() = observed?.load?.takeUnless { bodyweight }
    val kg get() = if (bodyweight) null else load?.kg ?: weight.toIntOrNull()?.takeIf { it in 1..75 }
    val reps get() = count.toIntOrNull()?.takeIf { it in 1..999 }
    val ready get() = reps != null && (bodyweight || kg != null)
    val settling get() = observed?.settled == false
    fun setReps(s: String) {
        queued = null
        edit = s.filter { it in '0'..'9' }.take(3)
    }
    fun setKg(s: String) {
        queued = null
        weight = s.filter { it in '0'..'9' }.take(2)
    }
    fun interrupt() {
        queued = null
        if (settling) observed = observed?.copy(valid = false, settled = true)
    }
    fun choose(rir: String): String? {
        if (!ready) return null
        if (!settling) return rir
        queued = rir.takeUnless { it == queued }
        return null
    }
    fun update(value: P1ObservedSet): String? {
        val prior = observed ?: return null
        if (prior.serial != value.serial || value.stopped == null) {
            interrupt()
            return null
        }
        if (value.reps != prior.reps || value.load != prior.load || !value.valid) queued = null
        observed = value
        if (value.settled && ready) return queued.also { queued = null }
        return null
    }
}

internal class P1DailyState(initial: P1Turn, val guest: P1Turn) {
    var owner by mutableStateOf(initial)
    var guestName by mutableStateOf("")
    var guestTurn by mutableStateOf(false)
        private set
    val turn get() = if (guestTurn) guest else owner
    var menu by mutableStateOf(false)
    var direct: P1PhoneLink? = null
    var manual by mutableStateOf(false)
    var linked by mutableStateOf(false)
    var idle by mutableStateOf(false)
    var failure by mutableStateOf<InnodigymP1DiagnosticResult?>(null)
    var uncertain by mutableStateOf(false)
    var load by mutableStateOf<P1ObservedLoad?>(null)
    var active by mutableStateOf<P1ObservedSet?>(null)
    var review by mutableStateOf<P1Check?>(null)
    var pending by mutableStateOf<P1SetDraft?>(null)
    var saving by mutableStateOf(false)
    var missed by mutableStateOf(false)
    private var seen = 0
    val safe get() = (manual || linked && idle) && !uncertain && active == null
    val changeable get() = safe && review == null && pending == null && !saving
    fun swap() {
        if (changeable && guestName.isNotBlank()) {
            guestTurn = !guestTurn
            menu = false
            missed = false
        }
    }
    fun disconnected() {
        if (active != null || linked && !idle) {
            uncertain = true
            missed = true
            menu = false
        }
        review?.interrupt()
        active = null
        load = null
        idle = false
        linked = false
        seen = 0
    }
    fun reading(tracker: InnodigymP1Observer, now: Long): String? {
        linked = true
        load = tracker.load
        idle = tracker.idle
        val observed = tracker.set
        if (!idle) menu = false
        if (observed == null) {
            if (active != null) {
                active = null
                missed = true
                uncertain = !idle
            }
            if (review?.settling == true) review?.interrupt()
            return null
        }
        if (observed.serial > seen) {
            if (review != null || pending != null || turn.finished || uncertain || turn.next?.bodyweight == true) {
                seen = observed.serial
                missed = true
                review?.interrupt()
                return null
            }
            active = observed
            if (observed.stopped != null) {
                active = null
                seen = observed.serial
                review = P1Check(now, (observed.stopped - observed.started).coerceAtLeast(0L), observed)
            }
            return null
        }
        if (idle && review?.settling == true) return review?.update(observed)
        return null
    }
    fun manualEntry(now: Long) {
        if (!changeable || turn.finished) return
        review = P1Check(now, bodyweight = turn.next?.bodyweight == true)
        missed = false
    }
    fun draft(rir: String, free: String): P1SetDraft? {
        val check = review ?: return null
        if (!safe || !check.ready || check.settling || pending != null || turn.finished) return null
        val next = turn.next
        val entry = P1RecordedSet(
            generateUUID(), next?.exercise ?: free, check.kg, check.reps ?: return null,
            rir.ifEmpty { null }, if (check.bodyweight) "Bodyweight" else check.load?.mode?.name ?: "Manual",
            check.bodyweight, next?.warmup == true, check.end, next?.setup.orEmpty(),
        )
        return P1SetDraft(turn.routine, turn.routineSet, entry.reps, entry.kg, check.load?.mode,
            check.duration, check.end, entry, turn.log, next?.reps).also { pending = it }
    }
}
