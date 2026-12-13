@file:OptIn(kotlin.uuid.ExperimentalUuidApi::class, com.juul.kable.ExperimentalApi::class)

package com.devil.phoenixproject.data.ble

import com.juul.kable.Advertisement
import com.juul.kable.Characteristic
import com.juul.kable.DiscoveredCharacteristic
import com.juul.kable.DiscoveredDescriptor
import com.juul.kable.DiscoveredService
import com.juul.kable.Peripheral
import com.juul.kable.WriteType
import com.juul.kable.characteristicOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class InnodigymP1DiagnosticsTest {
    private val service = Uuid.parse("0000fff0-0000-1000-8000-00805f9b34fb")
    private val notify = Uuid.parse("0000fff1-0000-1000-8000-00805f9b34fb")
    private val request = Uuid.parse("0000fff2-0000-1000-8000-00805f9b34fb")
    private val advertisement = object : Advertisement by CompositionAdvertisement(name = "P1 Max", uuids = listOf(service)) {
        override fun manufacturerData(companyIdentifierCode: Int): ByteArray? =
            "001f00a85dc3".hexToByteArray().takeIf { companyIdentifierCode == 0x912F }
    }

    @Test
    fun waitsForSubscriptionAndDisconnectsBeforeStalledObserverTeardown() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile())
        val subscriptionGate = CompletableDeferred<Unit>()
        val disconnected = CompletableDeferred<Unit>()
        val sent = Channel<String>(Channel.UNLIMITED)
        val peripheral = object : Peripheral by fake {
            override fun observe(characteristic: Characteristic, onSubscription: suspend () -> Unit): Flow<ByteArray> = flow {
                assertEquals(service, characteristic.serviceUuid)
                assertEquals(notify, characteristic.characteristicUuid)
                // Apple may deliver a different platform object for the FFF1 callback.
                assertFalse(characteristic is DiscoveredCharacteristic)
                try {
                    subscriptionGate.await()
                    onSubscription()
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { disconnected.await() }
                }
            }

            override suspend fun write(characteristic: Characteristic, data: ByteArray, writeType: WriteType) {
                assertEquals(request, characteristic.characteristicUuid)
                assertEquals(WriteType.WithoutResponse, writeType)
                sent.send(data.toHexString())
            }

            override suspend fun disconnect() {
                disconnected.complete(Unit)
                fake.disconnect()
            }
        }
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val service = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { peripheral }
        val probe = async { service.probe() }
        runCurrent()
        assertEquals(1, fake.connectCalls)
        assertTrue(sent.tryReceive().isFailure)

        subscriptionGate.complete(Unit)
        runCurrent()
        assertEquals("f507000126d8fa", sent.tryReceive().getOrThrow())

        probe.cancelAndJoin()
        assertEquals(1, fake.disconnectCalls)
        assertFalse(fake.scope.isActive)
        assertTrue(sent.tryReceive().isFailure)
    }

    @Test
    fun incompatibleGattProfileDisconnectsWithoutWriting() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile(writeProperties = 0x08))
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val service = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { fake }

        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(service.probe())
        assertTrue(fake.writes.isEmpty())
        assertTrue(fake.observations.isEmpty())
        assertEquals(1, fake.disconnectCalls)
        assertFalse(fake.scope.isActive)
    }

    @Test
    fun peripheralLossDuringReadReturnsFailureAndReleasesPeripheral() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile())
        val peripheral = object : Peripheral by fake {
            override suspend fun write(characteristic: Characteristic, data: ByteArray, writeType: WriteType) {
                fake.dropConnection()
            }
        }
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { peripheral }

        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(diagnostics.probe())
        assertFalse(fake.scope.isActive)
    }

    @Test
    fun cancelledRadioOperationOnALiveScreenSurfacesALinkFailure() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile())
        val peripheral = object : Peripheral by fake {
            override suspend fun write(characteristic: Characteristic, data: ByteArray, writeType: WriteType) {
                throw CancellationException("Radio disconnected")
            }
        }
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { peripheral }
        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(diagnostics.probe())
        assertEquals(1, fake.disconnectCalls)
    }

    @Test
    fun insufficientAttPayloadDisconnectsWithoutWriting() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile())
        val peripheral = object : Peripheral by fake {
            override suspend fun maximumWriteValueLengthForType(writeType: WriteType): Int = 20
        }
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { peripheral }

        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(diagnostics.probe())
        assertTrue(fake.writes.isEmpty())
        assertEquals(1, fake.disconnectCalls)
        assertFalse(fake.scope.isActive)
    }

    private val active = "f5280009040404060600000064006400310031000000000000000000000000000000000000695bfa".hexToByteArray()
    private val ack = "f50a00d00502008f69fa".hexToByteArray()

    private val idle = "f529000904020206060000005000500031003100830085000000000000000000000000000081f00ffa".hexToByteArray()

    private fun responding(
        fake: CompositionGattFake,
        sample: (Int) -> ByteArray? = { idle },
    ): Peripheral = object : Peripheral by fake {
        private var polls = 0
        override suspend fun read(characteristic: Characteristic): ByteArray =
            "WLT3266_R22_V227.02.23".encodeToByteArray()
        override suspend fun write(characteristic: Characteristic, data: ByteArray, writeType: WriteType) {
            fake.write(characteristic, data, writeType)
            val response = when {
                data.contentEquals(InnodigymP1Parser.EQUIPMENT_INFO_REQUEST) ->
                    "f51f0001001f00a85dc30002ee00140a0600000000000000000000000982fa".hexToByteArray()
                data.contentEquals(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST) ->
                    "f50f000902000000000000003c28fa".hexToByteArray()
                data.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST) -> sample(++polls)
                else -> error("Unexpected control write")
            }
            if (response == null) fake.dropConnection()
            else fake.notify(characteristicOf(service = service, characteristic = notify), response)
        }
    }

    @Test
    fun watchOptInAndReturnKeepOneConnectionOneSubscriptionAndNoImplicitCommands() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile())
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { responding(fake) }
        val actions = Channel<InnodigymP1Action>(Channel.CONFLATED)
        var frames = 0
        var controlled = 0
        val link = launch {
            diagnostics.observeSets(
                onSample = { frames++ },
                onFailure = { error("Unexpected failure") },
                controlIfReady = { actions.takeIf { frames == 3 } },
                onControlState = {
                    assertFalse(it.setArmed)
                    if (++controlled == 2) actions.cancel()
                },
            )
        }
        advanceTimeBy(4_000)
        assertEquals(2, controlled)
        assertTrue(frames > 3)
        assertEquals(1, fake.connectCalls)
        assertEquals(1, fake.observations.size)
        assertEquals(0, fake.disconnectCalls)
        assertEquals(1, fake.writes.count { it.bytes.contentEquals(InnodigymP1Parser.EQUIPMENT_INFO_REQUEST) })
        assertTrue(fake.writes.drop(2).all { it.bytes.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST) })
        link.cancelAndJoin()
        assertEquals(1, fake.disconnectCalls)
    }

    @Test
    fun creationFailureRetriesOnlyTwiceWithoutAnyWriteAndReleasesEachPeripheral() = runTest {
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val attempts = mutableListOf<CompositionGattFake>()
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) {
            val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
            attempts.add(fake)
            object : Peripheral by fake {
                override suspend fun connect(): CoroutineScope = throw CancellationException("link not established")
            }
        }
        var losses = 0
        val result = diagnostics.observeSets({}, { losses++ }, canReconnect = { true })
        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(result)
        assertEquals(3, attempts.size)
        assertEquals(3, losses)
        assertTrue(attempts.all { it.disconnectCalls == 1 && !it.scope.isActive && it.writes.isEmpty() })
        assertTrue(testScheduler.currentTime >= 2_000)
    }

    @Test
    fun reconnectRequiresIdleAndNeverResumesAnInterruptedEffort() = runTest {
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        var attempts = 0
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) {
            val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
            fake.profileOverride = listOf(profile())
            val attempt = ++attempts
            responding(fake) { poll ->
                when {
                    poll > 2 -> null
                    attempt == 1 -> idle
                    else -> active
                }
            }
        }
        var losses = 0
        val result = diagnostics.observeSets({}, { losses++ }, canReconnect = { true })
        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(result)
        assertEquals(2, attempts)
        assertEquals(2, losses)
    }

    @Test
    fun anIdleRadioLossCannotResumeAPhoneTrialOrRevokedScreen() = runTest {
        for (trial in listOf(true, false)) {
            val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
            val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
            fake.profileOverride = listOf(profile())
            var attempts = 0
            var losses = 0
            var enteredTrial = false
            val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) {
                attempts++
                responding(fake) { if (it <= 2) idle else null }
            }
            val result = diagnostics.observeSets(
                onSample = {},
                onFailure = { losses++ },
                controlIfReady = { if (trial) Channel() else null },
                onControlState = { enteredTrial = true },
                canReconnect = { !enteredTrial && losses == 0 },
            )
            assertIs<InnodigymP1DiagnosticResult.ReadFailed>(result)
            assertEquals(trial, enteredTrial)
            assertEquals(1, losses)
            assertEquals(1, attempts)
            assertEquals(1, fake.disconnectCalls)
            assertTrue(fake.writes.drop(2).all { it.bytes.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST) })
        }
    }

    @Test
    fun automaticRetryCannotSwitchToAnotherP1Max() = runTest {
        val other = object : Advertisement by advertisement {
            override val identifier = CompositionAdvertisement("00000000-0000-0000-0000-001122334456").identifier
        }
        var scans = 0
        val scanner = BleScannerCoordinator(backgroundScope) {
            flowOf(if (++scans == 1) advertisement else other)
        }
        var attempts = 0
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { ad ->
            val fake = CompositionGattFake(ad, StandardTestDispatcher(testScheduler))
            attempts++
            object : Peripheral by fake {
                override suspend fun connect(): CoroutineScope = throw CancellationException("no link")
            }
        }
        assertIs<InnodigymP1DiagnosticResult.NotFound>(
            diagnostics.observeSets({}, {}, canReconnect = { true }),
        )
        assertEquals(2, scans)
        assertEquals(1, attempts)
    }

    @Test
    fun retainedControlRejectsAResponseAcrossSleepOrAnExpiredPollInterval() = runTest {
        val sample = checkNotNull(InnodigymP1Parser.decodeWorkoutTelemetry(idle))
        for (gapBeforeRead in listOf(true, false)) {
            var elapsed = 0L
            var retained = false
            val read = guardedP1Telemetry(
                read = {
                    if (!gapBeforeRead) elapsed += 1_301
                    retained = true
                    sample
                },
                required = { retained },
                elapsed = { elapsed },
            )
            if (gapBeforeRead) {
                elapsed += 1_301
                retained = true
            }
            assertFailsWith<IllegalStateException> { read() }
        }
    }

    @Test
    fun retainedReadDoesNotRefreshAStaleGrantWhenPhoneResumesDuringTransfer() = runTest {
        val sample = checkNotNull(InnodigymP1Parser.decodeWorkoutTelemetry(idle))
        var elapsed = 0L
        var retained = false
        var delayMs = 5_000L
        val read = guardedP1Telemetry(
            read = {
                elapsed += delayMs
                retained = false
                sample
            },
            required = { retained },
            elapsed = { elapsed },
        )
        assertEquals(sample, read()) // An ordinary foreground read is unchanged.
        delayMs = 1_300L
        retained = true
        assertEquals(sample, read())
        delayMs++
        retained = true
        assertFailsWith<IllegalStateException> { read() }
    }

    @Test
    fun controlPollDiscardsResponsesReceivedBeforeAndDuringPacingWithoutRetry() = runTest {
        val responses = Channel<ByteArray>(Channel.UNLIMITED)
        val writes = mutableListOf<Long>()
        val transport = InnodigymP1ControlTransport(
            { writes.add(testScheduler.currentTime) }, responses, testScheduler.timeSource,
        )
        transport.send(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST)
        responses.send(active)
        launch { delay(250); responses.send(active) }
        val error = assertFailsWith<IllegalStateException> { transport.readTelemetry() }
        assertEquals("P1 Max telemetry timed out", error.message)
        assertEquals(listOf(0L, 300L), writes)
        assertEquals(1_200L, testScheduler.currentTime)
    }

    @Test
    fun stopRequiresAnAcknowledgmentAfterThePacedWrite() = runTest {
        val responses = Channel<ByteArray>(Channel.UNLIMITED)
        var stops = 0
        val transport = InnodigymP1ControlTransport(
            { if (it.contentEquals(InnodigymP1Control.stop())) stops++ }, responses, testScheduler.timeSource,
        )
        transport.send(InnodigymP1Parser.EQUIPMENT_STATUS_REQUEST)
        responses.send(ack)
        launch { delay(250); responses.send(ack) }
        val error = assertFailsWith<IllegalStateException> { transport.send(InnodigymP1Control.stop()) }
        assertEquals("P1 Max did not acknowledge stop", error.message)
        assertEquals(1, stops)
        assertEquals(1_200L, testScheduler.currentTime)
    }

    @Test
    fun aCancelledPollAndAnUnsolicitedSampleCannotReplaceThePostAckRead() = runTest {
        val responses = Channel<ByteArray>(Channel.UNLIMITED)
        val transport = InnodigymP1ControlTransport({ frame ->
            if (frame.contentEquals(InnodigymP1Control.stop())) {
                responses.send(active)
                responses.send(ack)
                responses.send(active)
            } else {
                assertTrue(frame.contentEquals(InnodigymP1Parser.WORKOUT_TELEMETRY_REQUEST))
                assertTrue(responses.tryReceive().isFailure)
                responses.send(active)
            }
        }, responses, testScheduler.timeSource)
        transport.send(InnodigymP1Control.stop())
        assertEquals(4, transport.readTelemetry().phaseOneRaw)
        assertEquals(300L, testScheduler.currentTime)
    }

    @Test
    fun aClosedStreamBlocksStartButDoesNotSuppressTheStopAttempt() = runTest {
        val responses = Channel<ByteArray>(Channel.UNLIMITED)
        val writes = mutableListOf<String>()
        val transport = InnodigymP1ControlTransport(
            { writes.add(it.toHexString()) }, responses, testScheduler.timeSource,
        )
        responses.close()
        assertFailsWith<IllegalStateException> { transport.send(InnodigymP1Control.start()) }
        assertFailsWith<IllegalStateException> { transport.send(InnodigymP1Control.stop()) }
        assertEquals(listOf(InnodigymP1Control.stop().toHexString()), writes)
    }

    @Test
    fun setupFailureWarnsBeforeDisconnectEvenWhenCallbackFails() = runTest {
        val fake = CompositionGattFake(advertisement, StandardTestDispatcher(testScheduler))
        fake.profileOverride = listOf(profile(writeProperties = 0x08))
        val scanner = BleScannerCoordinator(backgroundScope) { flowOf(advertisement) }
        val diagnostics = InnodigymP1Diagnostics(scanner, BluetoothReadiness { true }) { fake }
        val reports = mutableListOf<Int>()
        val result = diagnostics.control(Channel(), {}, onLinkFailure = {
            reports.add(fake.disconnectCalls)
            error("Failed to render")
        })
        assertIs<InnodigymP1DiagnosticResult.ReadFailed>(result)
        assertEquals(listOf(0), reports)
        assertEquals(1, fake.disconnectCalls)
        assertFalse(fake.scope.isActive)
    }

    private fun profile(writeProperties: Int = 0x04): DiscoveredService =
        object : DiscoveredService {
            override val serviceUuid = service
            override val characteristics = listOf(
                characteristic(notify, 0x10),
                characteristic(request, writeProperties),
            )
        }

    private fun characteristic(uuid: Uuid, flags: Int): DiscoveredCharacteristic =
        object : DiscoveredCharacteristic {
            override val serviceUuid = service
            override val characteristicUuid = uuid
            override val properties = Characteristic.Properties(flags)
            override val descriptors = emptyList<DiscoveredDescriptor>()
        }
}
