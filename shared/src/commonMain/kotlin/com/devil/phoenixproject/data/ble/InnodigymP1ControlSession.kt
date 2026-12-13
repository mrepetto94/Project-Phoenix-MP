package com.devil.phoenixproject.data.ble

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** Deadline to request Stop. A BLE timeout cannot guarantee a physical stop. */
internal const val P1_SET_LIMIT_SECONDS = 180

internal sealed interface InnodigymP1Action {
    data class Configure(val mode: InnodigymP1Mode, val rawLoad: Int) : InnodigymP1Action
    data object Start : InnodigymP1Action
    data class StartAt(val expectedRawLoad: Int, val extended: Boolean = false) : InnodigymP1Action
    data class StartSet(val expectedRawLoad: Int, val physicalStopVerified: Boolean) : InnodigymP1Action
    data object Stop : InnodigymP1Action
}

internal data class InnodigymP1ControlState(
    val telemetry: InnodigymP1Parser.WorkoutTelemetry,
    val mayBeRunning: Boolean,
    val processed: InnodigymP1Action? = null,
    val setArmed: Boolean = false,
    val stopping: Boolean = false,
) {
    val canConfigure: Boolean
        get() = !mayBeRunning && !stopping && telemetry.isAtRest() && telemetry.modeRaw == telemetry.secondModeRaw

    val canStart: Boolean
        get() = canConfigure && telemetry.hasStandardLoad(telemetry.loadFieldsRaw[0])

    val canStartSet: Boolean
        get() = setArmed && canStart

    val runningConfirmed: Boolean
        get() = mayBeRunning && !stopping && telemetry.phaseOneRaw == 4 && telemetry.phaseTwoRaw == 4
}

private fun InnodigymP1Parser.WorkoutTelemetry.isAtRest(): Boolean =
    // During ramp-up the load fields may still be 49 even when both phases report 4.
    phaseOneRaw == 2 && phaseTwoRaw == 2 && loadFieldsRaw[2] == 49 && loadFieldsRaw[3] == 49

private fun InnodigymP1Parser.WorkoutTelemetry.hasStandardLoad(expected: Int): Boolean =
    modeRaw == InnodigymP1Mode.Standard.code && secondModeRaw == modeRaw &&
        expected in InnodigymP1Mode.Standard.observedLoads &&
        loadFieldsRaw[0] == expected && loadFieldsRaw[1] == expected

internal suspend fun runInnodigymP1Control(
    initial: InnodigymP1Parser.WorkoutTelemetry,
    actions: ReceiveChannel<InnodigymP1Action>,
    send: suspend (ByteArray) -> Unit,
    readTelemetry: suspend () -> InnodigymP1Parser.WorkoutTelemetry,
    onState: (InnodigymP1ControlState) -> Unit,
    onLinkFailure: () -> Unit = {},
) {
    var telemetry = initial
    var mayBeRunning = false
    var stopping = false
    // Connection-local only. A reconnect must prove the release path again.
    var setArmed = false
    fun state(processed: InnodigymP1Action? = null) =
        InnodigymP1ControlState(telemetry, mayBeRunning, processed, setArmed, stopping)

    suspend fun awaitTelemetry(matches: (InnodigymP1Parser.WorkoutTelemetry) -> Boolean) {
        checkNotNull(withTimeoutOrNull(2_500) {
            telemetry = readTelemetry()
            while (!matches(telemetry)) {
                delay(1) // Keep the timeout cancellable even with buffered notifications.
                telemetry = readTelemetry()
            }
            telemetry
        }) { "P1 Max did not confirm the requested state" }
    }

    suspend fun stop() {
        stopping = true
        onState(state())
        // The transport discards pre-stop samples through the matching Stop ACK.
        send(InnodigymP1Control.stop())
        awaitTelemetry { it.isAtRest() }
        mayBeRunning = false
        stopping = false
        while (actions.tryReceive().isSuccess) {
            // Inputs arriving during shutdown belong to the old set, never the next one.
        }
    }

    // Select atomically so a poll boundary cannot cancel an already received Stop.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun nextAction(): ChannelResult<InnodigymP1Action>? = select {
        actions.onReceiveCatching { it }
        onTimeout(300L) { null }
    }

    var manualStop = false
    fun interrupt(action: ChannelResult<InnodigymP1Action>) {
        manualStop = action.getOrNull() == InnodigymP1Action.Stop && state().runningConfirmed
    }

    // Stop also preempts a start waiting in the paced writer. Once a start might
    // have reached the radio we always request release, even if the write throws.
    suspend fun <T : Any> unlessInterrupted(operation: suspend () -> T): T? = coroutineScope {
        val pending = async(start = CoroutineStart.UNDISPATCHED) { operation() }
        try {
            select {
                actions.onReceiveCatching {
                    interrupt(it)
                    null
                }
                pending.onAwait { it }
            }
        } finally {
            pending.cancel()
        }
    }

    suspend fun runStandard(
        expectedRawLoad: Int,
        extended: Boolean = false,
        fullSet: Boolean = false,
        freshCheck: Boolean = true,
    ) {
        if (extended && expectedRawLoad != 20) return
        fun matches() = state().canStart && telemetry.loadFieldsRaw[0] == expectedRawLoad
        if (!matches()) return
        if (freshCheck) {
            telemetry = unlessInterrupted(readTelemetry) ?: return
            if (!matches()) return
        }
        manualStop = false
        mayBeRunning = true
        onState(state())
        val limit = when {
            fullSet -> P1_SET_LIMIT_SECONDS
            extended -> 15
            else -> 10
        }
        withTimeoutOrNull(limit.seconds) {
            if (freshCheck) {
                val queued = actions.tryReceive()
                if (queued.isSuccess || queued.isClosed) return@withTimeoutOrNull
                unlessInterrupted { send(InnodigymP1Control.start()) } ?: return@withTimeoutOrNull
            } else {
                send(InnodigymP1Control.start())
            }
            val started = withTimeoutOrNull(2_500) confirmation@{
                do {
                    telemetry = unlessInterrupted(readTelemetry) ?: return@confirmation false
                    check(telemetry.hasStandardLoad(expectedRawLoad)) { "P1 Max changed configuration during start" }
                    if (!state().runningConfirmed) delay(1)
                } while (!state().runningConfirmed)
                true
            }
            checkNotNull(started) { "P1 Max did not confirm start" }
            if (!started) return@withTimeoutOrNull
            while (!telemetry.isAtRest()) {
                check(state().runningConfirmed && telemetry.hasStandardLoad(expectedRawLoad)) {
                    "P1 Max phase or configuration changed during the set"
                }
                onState(state())
                val action = nextAction()
                if (action != null) {
                    interrupt(action)
                    break
                }
                telemetry = unlessInterrupted {
                    // A full set cannot keep running until its deadline without feedback.
                    if (fullSet) checkNotNull(withTimeoutOrNull(2_500) { readTelemetry() }) {
                        "P1 Max lost telemetry during the set"
                    } else readTelemetry()
                } ?: break
            }
            check(telemetry.hasStandardLoad(expectedRawLoad)) { "P1 Max configuration changed before release" }
        }
        stop()
        check(telemetry.hasStandardLoad(expectedRawLoad)) { "P1 Max configuration changed on release" }
        if (!fullSet && freshCheck && expectedRawLoad == 20 && manualStop) {
            setArmed = true
        }
    }

    try {
        onState(state())
        while (true) {
            val next = nextAction()
            if (next?.isClosed == true) break
            val action = next?.getOrNull()
            when (action) {
                is InnodigymP1Action.Configure -> {
                    if (state().canConfigure) {
                        send(InnodigymP1Control.configure(action.mode, action.rawLoad))
                        awaitTelemetry {
                            it.modeRaw == action.mode.code && it.secondModeRaw == action.mode.code &&
                                it.loadFieldsRaw.take(2) == listOf(action.rawLoad, action.rawLoad) &&
                                it.isAtRest()
                        }
                    }
                }
                InnodigymP1Action.Start -> runStandard(telemetry.loadFieldsRaw[0], freshCheck = false)
                is InnodigymP1Action.StartAt -> runStandard(action.expectedRawLoad, extended = action.extended)
                is InnodigymP1Action.StartSet -> {
                    if (action.physicalStopVerified && state().canStartSet) {
                        runStandard(action.expectedRawLoad, fullSet = true)
                    }
                }
                InnodigymP1Action.Stop -> stop()
                null -> telemetry = readTelemetry()
            }
            onState(state(action))
        }
    } catch (error: Exception) {
        // Warn before waiting for a best-effort Stop or disconnect. An independently
        // cancelled GATT operation is a failure while the caller remains active.
        if (currentCoroutineContext().isActive) {
            runCatching { onLinkFailure() }.exceptionOrNull()?.let(error::addSuppressed)
        }
        throw error
    } finally {
        if (mayBeRunning) {
            withContext(NonCancellable) {
                // This is a best-effort release only. Do not publish idle, save or
                // resume from this path. Link loss still requires a physical stop.
                try {
                    withTimeoutOrNull(750) { send(InnodigymP1Control.stop()) }
                } catch (_: Exception) {
                    // Preserve the session failure that initiated cleanup.
                }
            }
        }
    }
}
