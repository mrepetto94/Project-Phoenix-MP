package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

internal sealed interface InnodigymP1Action {
    data class Configure(val mode: InnodigymP1Mode, val rawLoad: Int) : InnodigymP1Action
    data object Start : InnodigymP1Action
    data class StartAt(val expectedRawLoad: Int, val extended: Boolean = false) : InnodigymP1Action
    data object Stop : InnodigymP1Action
}

internal data class InnodigymP1ControlState(
    val telemetry: InnodigymP1Parser.WorkoutTelemetry,
    val mayBeRunning: Boolean,
    val processed: InnodigymP1Action? = null,
) {
    val canConfigure: Boolean
        get() = !mayBeRunning && telemetry.isAtRest() && telemetry.modeRaw == telemetry.secondModeRaw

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
    fun publish(processed: InnodigymP1Action? = null) =
        onState(InnodigymP1ControlState(telemetry, mayBeRunning, processed))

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

    // Only Stop is meaningful during a set. Any other queued intent, including
    // channel closure, interrupts the set rather than being replayed afterwards.
    suspend fun readUnlessInterrupted(): InnodigymP1Parser.WorkoutTelemetry? = coroutineScope {
        val reading = async(start = CoroutineStart.UNDISPATCHED) { readTelemetry() }
        try {
            select {
                actions.onReceiveCatching { null }
                reading.onAwait { it }
            }
        } finally {
            reading.cancel()
        }
    }

    // Select atomically so a poll boundary cannot cancel an already received Stop.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun nextAction(): ChannelResult<InnodigymP1Action>? = select {
        actions.onReceiveCatching { it }
        onTimeout(300L) { null }
    }

    suspend fun runStandard(expectedRawLoad: Int, extended: Boolean = false) {
        // Extra time is opt-in for a single trial at the minimum setting only.
        if (extended && expectedRawLoad != 20) return
        if (!InnodigymP1ControlState(telemetry, mayBeRunning).canStart ||
            telemetry.loadFieldsRaw[0] != expectedRawLoad
        ) return

        // Arm cleanup before writing because a write may reach the device even if it throws.
        mayBeRunning = true
        publish()
        withTimeoutOrNull(if (extended) 15.seconds else 10.seconds) {
            send(InnodigymP1Control.start())
            val started = withTimeoutOrNull(2_500) confirmation@{
                do {
                    telemetry = readUnlessInterrupted() ?: return@confirmation false
                } while (telemetry.phaseOneRaw != 4 || telemetry.phaseTwoRaw != 4)
                true
            }
            checkNotNull(started) { "P1 Max did not confirm start" }
            if (!started) return@withTimeoutOrNull
            while (!telemetry.isAtRest()) {
                check(telemetry.modeRaw == InnodigymP1Mode.Standard.code &&
                    telemetry.secondModeRaw == telemetry.modeRaw &&
                    telemetry.loadFieldsRaw.take(2) == listOf(expectedRawLoad, expectedRawLoad)
                ) { "P1 Max configuration changed during the set" }
                publish()
                if (nextAction() != null) break
                telemetry = readUnlessInterrupted() ?: break
            }
        }
        stop()
    }

    publish()
    try {
        while (true) {
            val next = nextAction()
            if (next?.isClosed == true) break
            val action = next?.getOrNull()

            when (action) {
                is InnodigymP1Action.Configure -> {
                    if (InnodigymP1ControlState(telemetry, mayBeRunning).canConfigure) {
                        send(InnodigymP1Control.configure(action.mode, action.rawLoad))
                        awaitTelemetry {
                            it.modeRaw == action.mode.code && it.secondModeRaw == action.mode.code &&
                                it.loadFieldsRaw.take(2) == listOf(action.rawLoad, action.rawLoad) &&
                                it.isAtRest()
                        }
                    }
                }
                InnodigymP1Action.Start -> runStandard(telemetry.loadFieldsRaw[0])
                is InnodigymP1Action.StartAt -> {
                    if (InnodigymP1ControlState(telemetry, mayBeRunning).canStart &&
                        telemetry.loadFieldsRaw[0] == action.expectedRawLoad
                    ) {
                        val fresh = readUnlessInterrupted()
                        if (fresh != null) {
                            telemetry = fresh
                            runStandard(action.expectedRawLoad, action.extended)
                        }
                    }
                }
                InnodigymP1Action.Stop -> stop()
                null -> telemetry = readTelemetry()
            }
            publish(action)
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
