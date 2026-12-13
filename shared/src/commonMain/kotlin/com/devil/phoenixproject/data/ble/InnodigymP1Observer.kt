package com.devil.phoenixproject.data.ble

/** Read-only timeline for sets started on the panel. Measurement starts at
 * a known idle baseline, never by joining an effort part way through. */
internal data class P1ObservedLoad(val mode: InnodigymP1Mode, val kg: Int)
internal data class P1ObservedSet(
    val serial: Int,
    val load: P1ObservedLoad?,
    val started: Long,
    val stopped: Long? = null,
    val first: Int = 0,
    val second: Int = 0,
    val valid: Boolean = true,
    val settled: Boolean = false,
) {
    val reps: Int? get() = first.takeIf { valid && it == second && it in 1..999 }
}

internal class InnodigymP1Observer {
    var idle = false
        private set
    var load: P1ObservedLoad? = null
        private set
    var set: P1ObservedSet? = null
        private set
    private var baseline: List<Int>? = null
    private var counter = 0
    private var idleSamples = 0
    private var lastAt: Long? = null

    fun reset() {
        idle = false
        baseline = null
        load = null
        set = null
        idleSamples = 0
        lastAt = null
    }

    fun sample(t: InnodigymP1Parser.WorkoutTelemetry, now: Long) {
        if (lastAt?.let { now < it || now - it > 2500L } == true) reset()
        lastAt = now
        val mode = InnodigymP1Mode.entries.firstOrNull { it.code == t.modeRaw && it.code == t.secondModeRaw }
        val raw = t.loadFieldsRaw
        load = if (mode != null && raw[0] == raw[1] && raw[0] in 10..750 && raw[0] % 10 == 0)
            P1ObservedLoad(mode, raw[0] / 10) else null
        val atRest = InnodigymP1ControlState(t, false).canConfigure
        val moving = t.phaseOneRaw == 4 && t.phaseTwoRaw == 4
        val last = set
        val counts = t.repetitionFieldsRaw
        val wasIdle = idle
        idleSamples = if (atRest) (idleSamples + 1).coerceAtMost(2) else 0
        idle = idleSamples >= 2
        if (moving && (last == null || last.stopped != null)) {
            if (last?.stopped != null && !last.settled) { reset(); return }
            if (baseline == null) return
            set = P1ObservedSet(++counter, load, now)
        }
        val effort = set
        if (effort == null) {
            if (atRest && (idle || wasIdle)) baseline = counts
            return
        }
        // The previous set freezes only after the last delayed cable report.
        if (effort.settled) {
            if (atRest) baseline = counts
            return
        }
        val origin = baseline ?: return
        val a = counts[0] - origin[0]
        val b = counts[1] - origin[1]
        val stableLoad = effort.load.takeIf { effort.stopped != null || !moving || it == load }
        val stopped = effort.stopped ?: now.takeIf { idle }
        val settled = stopped != null && idle && now - stopped >= 6_000
        set = effort.copy(
            load = stableLoad, stopped = stopped, first = a, second = b,
            valid = effort.valid && a >= effort.first && b >= effort.second && a <= 999 && b <= 999,
            settled = settled,
        )
        if (settled) baseline = counts
    }
}
