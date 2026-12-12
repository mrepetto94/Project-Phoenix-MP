package com.devil.phoenixproject.data.ble

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Two independent cumulative fields, with no assumption about cable order. */
internal data class InnodigymP1Count(
    val first: Int,
    val second: Int,
    val valid: Boolean,
    val settling: Boolean,
)

/** One instance per BLE connection. Feed every control publication, including pre-write arming. */
internal class InnodigymP1Reps(private val clock: TimeSource = TimeSource.Monotonic) {
    private var armed = false
    private var baseline = emptyList<Int>()
    private var idleSince: TimeMark? = null
    private var count: InnodigymP1Count? = null

    fun update(state: InnodigymP1ControlState): InnodigymP1Count? {
        val data = state.telemetry
        val fields = data.repetitionFieldsRaw
        if (state.mayBeRunning && !armed) {
            baseline = fields
            idleSince = null
            count = null
        }
        armed = state.mayBeRunning
        if (count == null) {
            if (!armed || data.phaseOneRaw != 4 || data.phaseTwoRaw != 4) return null
            count = InnodigymP1Count(0, 0, valid = true, settling = false)
        }

        // The first 2905 trial showed a second increment 5.07 s after returning to idle.
        if (idleSince == null && state.canConfigure) idleSince = clock.markNow()
        val frozen = idleSince?.elapsedNow()?.let { it >= 6.seconds } ?: false
        val previous = checkNotNull(count)
        val first = fields[0] - baseline[0]
        val second = fields[1] - baseline[1]
        val changedAfterGuard = frozen && (first != previous.first || second != previous.second)
        val valid = previous.valid && first >= previous.first && second >= previous.second && !changedAfterGuard
        val settling = idleSince != null && !frozen
        count = if (valid) {
            InnodigymP1Count(first, second, valid = true, settling = settling)
        } else {
            previous.copy(valid = false, settling = settling)
        }
        return count
    }
}
