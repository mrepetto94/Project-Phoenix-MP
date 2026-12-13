package com.devil.phoenixproject.data.ble

import co.touchlab.kermit.Logger
import com.devil.phoenixproject.domain.model.elapsedRealtimeMillis
import com.devil.phoenixproject.util.BleConstants
import com.devil.phoenixproject.util.rethrowIfCancellation
import com.juul.kable.Advertisement
import com.juul.kable.Identifier
import com.juul.kable.Peripheral
import com.juul.kable.WriteType
import com.juul.kable.characteristicOf
import com.juul.kable.logs.Logging
import com.juul.kable.notify
import com.juul.kable.writeWithoutResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal sealed interface InnodigymP1DiagnosticResult {
    data class Read(val snapshot: InnodigymP1Snapshot) : InnodigymP1DiagnosticResult
    data object BluetoothUnavailable : InnodigymP1DiagnosticResult
    data object NotFound : InnodigymP1DiagnosticResult
    data object ReadFailed : InnodigymP1DiagnosticResult
}

/** The P1 protocol has no request IDs. Only one control request can be outstanding. */
internal class InnodigymP1ControlTransport(
    write: suspend (ByteArray) -> Unit,
    private val responses: ReceiveChannel<ByteArray>,
    clock: TimeSource = TimeSource.Monotonic,
) {
    private val stop = InnodigymP1Control.stop()
    private val pacedSend = InnodigymP1PacedWriter(clock, prepare = { frame ->
        // Drain *after* pacing. A cancelled request can still deliver a notification
        // while waiting for this write. A dead stream must never prevent a Stop attempt.
        var pending = responses.tryReceive()
        while (pending.isSuccess) {
            currentCoroutineContext().ensureActive()
            pending = responses.tryReceive()
        }
        check(!pending.isClosed || frame.contentEquals(stop)) { "P1 Max notification stream ended" }
        currentCoroutineContext().ensureActive()
    }, write = write)

    suspend fun sendIfCurrent(frame: ByteArray, valid: () -> Boolean): Boolean {
        // Stop must always use send(), including its acknowledgement check.
        check(!frame.contentEquals(stop))
        return pacedSend(frame, valid)
    }

    suspend fun send(frame: ByteArray) {
        pacedSend(frame)
        if (frame.contentEquals(stop)) {
            // A cancelled poll can also reply after the Stop write. Discard everything
            // through the matching acknowledgment before requesting idle telemetry.
            checkNotNull(withTimeoutOrNull(900) {
                responses.receiveDecoded { it.takeIf(InnodigymP1Parser::isStopAcknowledgment) }
            }) { "P1 Max did not acknowledge stop" }
        }
    }

    suspend fun readTelemetry(): InnodigymP1Parser.WorkoutTelemetry {
        pacedSend(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST)
        // No retry: a late reply to the first request cannot be distinguished from a new sample.
        return checkNotNull(withTimeoutOrNull(900) {
            responses.receiveDecoded(InnodigymP1Parser::decodeWorkoutTelemetry)
        }) { "P1 Max telemetry timed out" }
    }
}

private val foregroundOnly: () -> Boolean = { false }

/** One reader per live control session. The elapsed clock counts sleep even if
 * coroutine timers are suspended. Only decoded BLE replies refresh the baseline. */
internal fun guardedP1Telemetry(
    read: suspend () -> InnodigymP1Parser.WorkoutTelemetry,
    required: () -> Boolean,
    elapsed: () -> Long = ::elapsedRealtimeMillis,
): suspend () -> InnodigymP1Parser.WorkoutTelemetry {
    if (required === foregroundOnly) return read
    var previous = elapsed()
    return {
        val retained = required()
        val started = elapsed()
        // Allow the post-Stop read after its ACK, but never present a late
        // response as current. Failure runs the normal release/teardown path.
        val sample = read()
        val received = elapsed()
        if (retained || required()) {
            check(started >= previous && received >= started && received - previous in 0L..1_300L) {
                "P1 Max lost continuous telemetry"
            }
        }
        previous = received
        sample
    }
}

/** A single P1 Max peripheral shared exclusively between diagnostics and control. */
@OptIn(ExperimentalUuidApi::class)
internal class InnodigymP1Diagnostics(
    private val scanner: BleScannerCoordinator,
    private val bluetooth: BluetoothReadiness,
    private val createPeripheral: (Advertisement) -> Peripheral = {
        Peripheral(it) {
            logging {
                identifier = "P1 Max"
                level = Logging.Level.Events
                format = Logging.Format.Compact
            }
        }
    },
) {
    private val probeLock = Mutex()
    private val log = Logger.withTag("InnodigymP1Diagnostics")

    suspend fun probe(): InnodigymP1DiagnosticResult = useP1Link { send, responses ->
        InnodigymP1DiagnosticResult.Read(readInnodigymP1Snapshot(send, responses))
    }

    // The physical link outlives an optional watch-control lease. A transfer
    // happens only at a completed, idle poll, never by cancelling a read.
    suspend fun observeSets(
        onSample: (InnodigymP1Parser.WorkoutTelemetry) -> Unit,
        onFailure: () -> Unit,
        controlIfReady: () -> ReceiveChannel<InnodigymP1Action>? = { null },
        onControlState: (InnodigymP1ControlState) -> Unit = {},
        canReconnect: () -> Boolean = { false },
        requiresContinuousTelemetry: () -> Boolean = foregroundOnly,
    ): InnodigymP1DiagnosticResult {
        var retries = 0
        var peer: Identifier? = null
        while (true) {
            var radioLost = false
            var reported = false
            var retry = false
            var safeAtLoss = true // No samples yet, including a failed initial connection.
            fun reportOnce() {
                if (reported) return
                reported = true
                // Capture pre-loss eligibility before the UI invalidates the
                // old session, its command channel and the physical Stop proof.
                val eligible = safeAtLoss && !requiresContinuousTelemetry() && canReconnect()
                onFailure()
                retry = eligible
            }
            val result = useP1Link(
                CONTROL_NOTIFICATION_CAPACITY, ::reportOnce, onRadioLoss = { radioLost = true },
                // The identifier is scoped to this screen, never persisted.
                acceptPeer = { id ->
                    if (peer == null) peer = id
                    id == peer
                },
            ) { send, responses ->
                var controlling = false
                val transport = InnodigymP1ControlTransport({ bytes ->
                    check(controlling || bytes.contentEquals(InnodigymP1Parser.EQUIPMENT_INFO_REQUEST) ||
                        bytes.contentEquals(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST) ||
                        bytes.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST))
                    send(bytes)
                }, responses)
                verifyFirmware()
                val snapshot = readInnodigymP1Snapshot(transport::send, responses)
                var sample = snapshot.telemetry
                var previousIdle = false
                while (currentCoroutineContext().isActive) {
                    safeAtLoss = InnodigymP1ControlState(sample, false).canConfigure
                    onSample(sample)
                    val actions = if (previousIdle && safeAtLoss) controlIfReady() else null
                    previousIdle = safeAtLoss
                    if (actions != null) {
                        controlling = true
                        try {
                            // A new lease always starts unarmed, even if this
                            // same connection has previously passed its trial.
                            runInnodigymP1Control(
                                sample, actions, transport::send,
                                guardedP1Telemetry(transport::readTelemetry, requiresContinuousTelemetry),
                                { state ->
                                    safeAtLoss = state.canConfigure
                                    onControlState(state)
                                }, ::reportOnce, sendIfCurrent = transport::sendIfCurrent,
                            )
                        } finally {
                            controlling = false
                        }
                        previousIdle = false
                    }
                    sample = transport.readTelemetry()
                }
                InnodigymP1DiagnosticResult.Read(snapshot)
            }
            // Recreate a disconnected peripheral only. A late notification on
            // a live connection cannot be matched safely to another request.
            if (!radioLost || !retry || retries == RECONNECT_DELAYS_MS.size) return result
            delay(RECONNECT_DELAYS_MS[retries++])
            if (requiresContinuousTelemetry() || !canReconnect()) return result
        }
    }

    private suspend fun Peripheral.verifyFirmware() {
        val firmware = checkNotNull(withTimeoutOrNull(1_200) {
            read(characteristicOf(service = service, characteristic = firmwareCharacteristic))
        }) { "P1 Max firmware read timed out" }
        check(firmware.decodeToString().trimEnd(0.toChar()) == TESTED_FIRMWARE) {
            "P1 Max radio firmware differs from the control capture"
        }
    }

    // Preserve control(actions) { state -> ... } for the diagnostic screen.
    suspend fun control(
        actions: ReceiveChannel<InnodigymP1Action>,
        onState: (InnodigymP1ControlState) -> Unit,
    ): InnodigymP1DiagnosticResult = control(actions, onState, {})

    suspend fun control(
        actions: ReceiveChannel<InnodigymP1Action>,
        onState: (InnodigymP1ControlState) -> Unit,
        onLinkFailure: () -> Unit = {},
    ): InnodigymP1DiagnosticResult {
        var reported = false
        fun reportOnce() {
            if (reported) return
            reported = true
            onLinkFailure()
        }

        return useP1Link(CONTROL_NOTIFICATION_CAPACITY, ::reportOnce) { send, responses ->
            verifyFirmware()
            val transport = InnodigymP1ControlTransport(send, responses)
            val snapshot = readInnodigymP1Snapshot(transport::send, responses)
            runInnodigymP1Control(
                snapshot.telemetry, actions, transport::send, transport::readTelemetry, onState, ::reportOnce,
                sendIfCurrent = transport::sendIfCurrent,
            )
            InnodigymP1DiagnosticResult.Read(snapshot)
        }
    }

    private suspend fun useP1Link(
        minimumNotificationCapacity: Int = DIAGNOSTIC_NOTIFICATION_CAPACITY,
        onLinkFailure: () -> Unit = {},
        onRadioLoss: () -> Unit = {},
        acceptPeer: (Identifier) -> Boolean = { true },
        session: suspend Peripheral.(suspend (ByteArray) -> Unit, ReceiveChannel<ByteArray>) -> InnodigymP1DiagnosticResult,
    ): InnodigymP1DiagnosticResult = probeLock.withLock {
        if (!bluetooth.isReady()) return InnodigymP1DiagnosticResult.BluetoothUnavailable

        try {
            val advertisement = withTimeoutOrNull(BleConstants.SCAN_TIMEOUT_MS) {
                scanner.advertisements().firstOrNull {
                    it.isConnectable != false && isInnodigymP1Max(
                        name = it.name ?: it.peripheralName,
                        advertisesVendorService = service in it.uuids,
                        manufacturerData = it.manufacturerData(COMPANY_ID),
                    ) && acceptPeer(it.identifier)
                }
            } ?: return InnodigymP1DiagnosticResult.NotFound

            val peripheral = createPeripheral(advertisement)
            var connected: CoroutineScope? = null
            try {
                val connectionScope = withTimeoutOrNull(BleConstants.CONNECTION_TIMEOUT_MS) {
                    val connectionScope = peripheral.connect()
                    connected = connectionScope
                    // CoreBluetooth negotiates the MTU itself and has no explicit request API.
                    val mtu = peripheral.requestMtuIfSupported(64)
                    val payloadCapacity = mtu?.minus(ATT_OVERHEAD)
                        ?: peripheral.maximumWriteValueLengthForType(WriteType.WithoutResponse)
                    check(payloadCapacity >= minimumNotificationCapacity) {
                        "P1 Max notification exceeds the negotiated MTU"
                    }
                    connectionScope
                } ?: error("P1 Max connection timed out")
                peripheral.withSubscription(connectionScope, session)
            } catch (error: Exception) {
                // Setup or subscription failures can precede the control loop.
                if (currentCoroutineContext().isActive) {
                    if (connected?.isActive != true) onRadioLoss()
                    runCatching { onLinkFailure() }.exceptionOrNull()?.let(error::addSuppressed)
                }
                throw error
            } finally {
                try {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(BleConstants.GATT_OPERATION_TIMEOUT_MS) {
                            peripheral.disconnect()
                        }
                    }
                } finally {
                    peripheral.close()
                }
            }
        } catch (error: Exception) {
            // A Kable operation can be cancelled by link loss while the screen
            // is still active. Only cancellation of our caller should hide the
            // failure result that drives the physical-stop warning.
            currentCoroutineContext().ensureActive()
            log.w { "P1 Max diagnostic read failed: ${error.message}" }
            InnodigymP1DiagnosticResult.ReadFailed
        }
    }

    private suspend fun Peripheral.withSubscription(
        connectionScope: CoroutineScope,
        session: suspend Peripheral.(suspend (ByteArray) -> Unit, ReceiveChannel<ByteArray>) -> InnodigymP1DiagnosticResult,
    ): InnodigymP1DiagnosticResult {
        val characteristics = services.filterNotNull().first().single { it.serviceUuid == service }.characteristics
        check(characteristics.single { it.characteristicUuid == notifyCharacteristic }.properties.notify)
        // Observe by UUID so Kable can associate callbacks carrying a different CoreBluetooth object.
        val notifications = characteristicOf(service = service, characteristic = notifyCharacteristic)
        val requests = characteristics.single {
            it.characteristicUuid == requestCharacteristic && it.properties.writeWithoutResponse
        }
        val subscribed = CompletableDeferred<Unit>()
        val responses = Channel<ByteArray>(Channel.BUFFERED)
        val observer = connectionScope.launch {
            try {
                observe(notifications, onSubscription = { subscribed.complete(Unit) }).collect { response ->
                    log.i {
                        val valid = InnodigymP1Parser.decodeFrame(response) != null
                        "P1 Max notification: ${response.size} bytes, validated frame=$valid"
                    }
                    responses.send(response)
                }
            } catch (error: Exception) {
                error.rethrowIfCancellation()
                responses.close(error)
                subscribed.completeExceptionally(error)
            } finally {
                responses.close()
                subscribed.completeExceptionally(IllegalStateException("P1 Max notification stream ended"))
            }
        }
        return try {
            checkNotNull(withTimeoutOrNull(BleConstants.GATT_OPERATION_TIMEOUT_MS) { subscribed.await() }) {
                "P1 Max notification subscription timed out"
            }
            session({ bytes ->
                checkNotNull(withTimeoutOrNull(900) { write(requests, bytes, WriteType.WithoutResponse) }) {
                    "P1 Max GATT write timed out"
                }
            }, responses)
        } finally {
            // Stop collecting without waiting for a potentially stalled GATT unsubscribe.
            // The caller disconnects the session and closes its peripheral next.
            observer.cancel()
        }
    }

    private companion object {
        val RECONNECT_DELAYS_MS = longArrayOf(1_000L, 2_500L)
        const val COMPANY_ID = 0x912F
        const val ATT_OVERHEAD = 3
        const val DIAGNOSTIC_NOTIFICATION_CAPACITY = 41
        const val CONTROL_NOTIFICATION_CAPACITY = 44
        const val TESTED_FIRMWARE = "WLT3266_R22_V227.02.23"
        val firmwareCharacteristic = Uuid.parse("0000fff3-0000-1000-8000-00805f9b34fb")
        val service = Uuid.parse("0000fff0-0000-1000-8000-00805f9b34fb")
        val notifyCharacteristic = Uuid.parse("0000fff1-0000-1000-8000-00805f9b34fb")
        val requestCharacteristic = Uuid.parse("0000fff2-0000-1000-8000-00805f9b34fb")
    }
}
