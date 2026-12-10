package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal sealed interface InnodigymP1Action {
    data class Configure(val mode: InnodigymP1Mode, val rawLoad: Int) : InnodigymP1Action
    data object Start : InnodigymP1Action
    data object Stop : InnodigymP1Action
}

internal data class InnodigymP1ControlState(
    val telemetry: InnodigymP1Parser.WorkoutTelemetry,
    val mayBeRunning: Boolean,
) {
    val canConfigure: Boolean
        get() = !mayBeRunning && telemetry.isAtRest()

    val canStart: Boolean
        get() = canConfigure && telemetry.modeRaw == InnodigymP1Mode.Standard.code &&
            telemetry.loadFieldsRaw[0] in InnodigymP1Mode.Standard.observedLoads &&
            telemetry.loadFieldsRaw[0] == telemetry.loadFieldsRaw[1]
}

private fun InnodigymP1Parser.WorkoutTelemetry.isAtRest(): Boolean =
    // During ramp-up the load fields may still be 49 even when both phases report 4.
    phaseOneRaw == 2 && phaseTwoRaw == 2 && loadFieldsRaw[2] == 49 && loadFieldsRaw[3] == 49

internal suspend fun runInnodigymP1Control(
    initial: InnodigymP1Parser.WorkoutTelemetry,
    actions: ReceiveChannel<InnodigymP1Action>,
    send: suspend (ByteArray) -> Unit,
    readTelemetry: suspend () -> InnodigymP1Parser.WorkoutTelemetry,
    onState: (InnodigymP1ControlState) -> Unit,
) {
    var telemetry = initial
    var mayBeRunning = false
    var deadline = TimeSource.Monotonic.markNow()
    fun publish() = onState(InnodigymP1ControlState(telemetry, mayBeRunning))

    suspend fun awaitTelemetry(matches: (InnodigymP1Parser.WorkoutTelemetry) -> Boolean) {
        checkNotNull(withTimeoutOrNull(2_500) {
            do {
                telemetry = readTelemetry()
            } while (!matches(telemetry))
            telemetry
        }) { "P1 Max did not confirm the requested state" }
    }

    suspend fun stop() {
        send(InnodigymP1Control.stop())
        awaitTelemetry { it.isAtRest() }
        mayBeRunning = false
    }

    publish()
    try {
        while (true) {
            val next = withTimeoutOrNull(300) { actions.receiveCatching() }
            if (next?.isClosed == true) break
            val action = next?.getOrNull()
            if (mayBeRunning && deadline.hasPassedNow()) stop()

            when (action) {
                is InnodigymP1Action.Configure -> {
                    if (InnodigymP1ControlState(telemetry, mayBeRunning).canConfigure) {
                        send(InnodigymP1Control.configure(action.mode, action.rawLoad))
                        awaitTelemetry {
                            it.modeRaw == action.mode.code && it.loadFieldsRaw.take(2) == listOf(action.rawLoad, action.rawLoad) &&
                                it.isAtRest()
                        }
                    }
                }
                InnodigymP1Action.Start -> {
                    if (InnodigymP1ControlState(telemetry, mayBeRunning).canStart) {
                        // Arm cleanup before writing because a write may reach the device even if it throws.
                        mayBeRunning = true
                        deadline = TimeSource.Monotonic.markNow() + 10.seconds
                        publish()
                        send(InnodigymP1Control.start())
                        awaitTelemetry { it.phaseOneRaw == 4 && it.phaseTwoRaw == 4 }
                    }
                }
                InnodigymP1Action.Stop -> stop()
                null -> telemetry = readTelemetry()
            }
            publish()
        }
    } finally {
        if (mayBeRunning) {
            withContext(NonCancellable) {
                // The physical stop is still required after a link loss.
                try {
                    withTimeoutOrNull(750) { send(InnodigymP1Control.stop()) }
                } catch (_: Exception) {
                    // Preserve the session failure that initiated cleanup.
                }
            }
        }
    }
}
