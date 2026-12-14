import Foundation
import Combine
import CoreBluetooth

/// A direct, single-owner link. No WCSession, retained pairing, or queued
/// commands. The only state carried between links is a possible failed Stop.
@MainActor
final class P1DirectRadio: NSObject, @preconcurrency ObservableObject {
    private static let serviceID = CBUUID(string: "FFF0")
    private static let notifyID = CBUUID(string: "FFF1")
    private static let writeID = CBUUID(string: "FFF2")
    private static let firmwareID = CBUUID(string: "FFF3")
    private static let unresolvedKey = "p1.watch.releaseUnconfirmed"

    let objectWillChange = ObservableObjectPublisher()
    var onChange: (() -> Void)?
    private(set) var failed = false
    private(set) var uncertain = UserDefaults.standard.bool(forKey: P1DirectRadio.unresolvedKey)
    var connecting: Bool { central != nil && !connected && !closing }
    var connected: Bool { central != nil && engine.connected }
    var fresh: Bool { engine.fresh(at: now) }
    var idle: Bool { engine.idle && fresh && !closing }
    var canTrial: Bool { !closing && engine.canTrial(at: now) }
    var canConfigure: Bool { !closing && engine.canConfigure(at: now) }
    var canStart: Bool { !closing && engine.canStart(at: now) }
    var canStop: Bool { engine.canStop }
    var trialVerified: Bool { fresh && !closing && engine.trialVerified }
    var trialRunning: Bool { fresh && engine.trialRunning }
    var busy: Bool { engine.busy || closing }
    var running: Bool { engine.running && fresh }
    var settling: Bool { engine.settling }
    var kg: Int? { fresh ? engine.kg : nil }
    var mode: String? { fresh ? engine.mode : nil }
    var reps: Int? { fresh ? engine.reps : nil }
    var provisionalReps: Bool { engine.provisionalReps }
    var completed: P1RadioSet? { saved.first ?? engine.completed }

    private var saved: [P1RadioSet] = []
    private var engine = P1RadioEngine()
    private var closing = false
    private var central: CBCentralManager?
    private var peer: CBPeripheral?
    private var candidate: CBPeripheral?
    private var request: CBCharacteristic?
    private var firmware: CBCharacteristic?
    private var stage: Stage = .off
    private enum Stage { case off, startup, scanning, connecting, services, channels, notifications, firmware, ready }
    private var wake: Task<Void, Never>?
    private var scanWindow: Task<Void, Never>?
    private var displayed: Display?
    private let origin = ContinuousClock.now
    private var now: Int64 {
        let parts = origin.duration(to: .now).components
        return parts.seconds * 1000 + parts.attoseconds / 1_000_000_000_000_000
    }

    override init() { super.init() }

    func connect() {
        guard central == nil, !uncertain, completed == nil else { return }
        failed = false
        closing = false
        engine = P1RadioEngine()
        stage = .startup
        central = CBCentralManager(delegate: self, queue: .main)
        setupTimeout(30000)
        publish()
    }

    func disconnect() {
        guard central != nil else { return }
        engine.cancelIntent()
        if engine.ownsResistance {
            closing = true
            engine.stop(at: now, deliberate: false)
            pump()
        } else {
            finish(failure: false)
        }
    }

    func suspendIntents() {
        engine.cancelIntent()
        pump()
    }

    func clearUncertainty() {
        guard central == nil && uncertain else { return }
        uncertain = false
        UserDefaults.standard.removeObject(forKey: Self.unresolvedKey)
        publish()
    }

    func consume(id: UUID) {
        if saved.first?.id == id { saved.removeFirst() }
        engine.consume(id: id)
        publish()
    }

    func canConfigure(kg: Int, mode: String) -> Bool {
        !closing && engine.canConfigure(kg: kg, mode: mode, at: now)
    }

    @discardableResult
    func configure(kg: Int, mode: String = "Standard") -> Bool {
        guard !closing, engine.configure(kg: kg, mode: mode, at: now) else { return false }
        pump()
        return true
    }

    @discardableResult
    func start(kg: Int, mode: String, trial: Bool) -> Bool {
        guard !closing, engine.start(kg: kg, mode: mode, trial: trial, at: now) else { return false }
        pump()
        return true
    }

    func stop() {
        engine.stop(at: now, deliberate: !closing)
        pump()
    }

    private struct Display: Equatable {
        var flags: [Bool]
        var kg: Int?
        var mode: String?
        var reps: Int?
        var setID: UUID?
    }

    private func publish() {
        let new = Display(flags: [connecting, connected, idle, canTrial, canConfigure, canStart,
                                  canStop, trialVerified, trialRunning, busy, running, settling,
                                  failed, uncertain, fresh, provisionalReps], kg: kg, mode: mode, reps: reps,
                          setID: completed?.id)
        guard displayed != new else { return }
        displayed = new
        objectWillChange.send()
        onChange?()
    }

    private func later(_ ms: Int64, _ action: @escaping @MainActor (P1DirectRadio) -> Void) -> Task<Void, Never> {
        Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .milliseconds(ms)) } catch { return }
            guard let self, !Task.isCancelled else { return }
            action(self)
        }
    }

    private func setupTimeout(_ ms: Int64) {
        wake?.cancel()
        wake = later(ms) { $0.finish(failure: true) }
    }

    private func chooseCandidate() {
        guard let peer = candidate, let central, stage == .scanning else { return }
        central.stopScan()
        candidate = nil
        self.peer = peer
        stage = .connecting
        peer.delegate = self
        setupTimeout(15000)
        central.connect(peer)
    }

    private func pump() {
        guard stage == .ready, let peer, let request else { publish(); return }
        guard peer.state == .connected else { finish(failure: true); return }
        wake?.cancel()
        let owned = engine.ownsResistance
        let frame = engine.next(at: now, writable: peer.canSendWriteWithoutResponse)
        guard !engine.failed else { finish(failure: true); return }
        if let frame {
            if !owned && engine.ownsResistance {
                // On process termination the next launch must not assume idle.
                UserDefaults.standard.set(true, forKey: Self.unresolvedKey)
            }
            peer.writeValue(frame, for: request, type: .withoutResponse)
        }
        if closing && !engine.ownsResistance { finish(failure: false); return }
        wake = later(engine.wakeDelay(at: now)) { $0.pump() }
        publish()
    }

    private func finish(failure: Bool) {
        wake?.cancel()
        scanWindow?.cancel()
        central?.stopScan()
        if let peer {
            peer.delegate = nil
            central?.cancelPeripheralConnection(peer)
        }
        central?.delegate = nil
        central = nil
        candidate = nil
        peer = nil
        request = nil
        firmware = nil
        stage = .off
        failed = failure
        uncertain = uncertain || engine.ambiguous
        if uncertain { UserDefaults.standard.set(true, forKey: Self.unresolvedKey) }
        saved.append(contentsOf: engine.reviewsOnDisconnect)
        engine = P1RadioEngine()
        closing = false
        publish()
    }

    private func channelFailure() {
        // When the GATT write path still exists, allow exactly the paced
        // release path to run. A broken notification stream cannot arm a set.
        if engine.ownsResistance, peer?.state == .connected, stage == .ready {
            closing = true
            engine.stop(at: now, deliberate: false)
            pump()
        } else {
            finish(failure: true)
        }
    }
}

extension P1DirectRadio: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        guard self.central === central else { return }
        if central.state == .unknown && stage == .startup { return }
        guard central.state == .poweredOn else { finish(failure: true); return }
        guard stage == .startup else { return }
        stage = .scanning
        setupTimeout(30000)
        central.scanForPeripherals(withServices: [Self.serviceID])
    }

    func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                        advertisementData: [String: Any], rssi RSSI: NSNumber) {
        guard self.central === central, stage == .scanning,
              (advertisementData[CBAdvertisementDataIsConnectable] as? NSNumber)?.boolValue != false,
              P1Wire.matches(
                name: advertisementData[CBAdvertisementDataLocalNameKey] as? String ?? peripheral.name,
                service: (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID])?.contains(Self.serviceID) == true,
                vendor: advertisementData[CBAdvertisementDataManufacturerDataKey] as? Data
              ) else { return }
        if let candidate {
            if candidate.identifier != peripheral.identifier { finish(failure: true) }
            return
        }
        // Do not silently choose one of two visible matching machines.
        candidate = peripheral
        scanWindow = later(650) { $0.chooseCandidate() }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard self.central === central, peer === peripheral, stage == .connecting else { return }
        guard peripheral.maximumWriteValueLength(for: .withoutResponse) >= 44 else { finish(failure: true); return }
        stage = .services
        setupTimeout(5000)
        peripheral.discoverServices([Self.serviceID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if self.central === central && peer === peripheral { finish(failure: true) }
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        if self.central === central && peer === peripheral { finish(failure: true) }
    }
}

extension P1DirectRadio: @preconcurrency CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peer === peripheral, stage == .services else { return }
        let services = peripheral.services?.filter { $0.uuid == Self.serviceID } ?? []
        guard error == nil, services.count == 1 else { finish(failure: true); return }
        stage = .channels
        setupTimeout(5000)
        peripheral.discoverCharacteristics([Self.notifyID, Self.writeID, Self.firmwareID], for: services[0])
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peer === peripheral, stage == .channels, service.uuid == Self.serviceID else { return }
        func channel(_ id: CBUUID) -> CBCharacteristic? {
            let matches = service.characteristics?.filter { $0.uuid == id } ?? []
            return matches.count == 1 ? matches.first : nil
        }
        guard error == nil, let rx = channel(Self.notifyID), rx.properties.contains(.notify),
              let tx = channel(Self.writeID), tx.properties.contains(.writeWithoutResponse),
              let fw = channel(Self.firmwareID), fw.properties.contains(.read) else {
            finish(failure: true)
            return
        }
        request = tx
        firmware = fw
        stage = .notifications
        setupTimeout(5000)
        peripheral.setNotifyValue(true, for: rx)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard peer === peripheral, characteristic.uuid == Self.notifyID,
              characteristic.service?.uuid == Self.serviceID else { return }
        guard error == nil, characteristic.isNotifying else { channelFailure(); return }
        guard stage == .notifications, let firmware else { return }
        stage = .firmware
        setupTimeout(1200)
        peripheral.readValue(for: firmware)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                    error: Error?) {
        guard peer === peripheral, characteristic.service?.uuid == Self.serviceID else { return }
        guard error == nil, let value = characteristic.value else { channelFailure(); return }
        if stage == .firmware && characteristic.uuid == Self.firmwareID {
            var bytes = Array(value)
            while bytes.last == 0 { bytes.removeLast() }
            guard bytes.elementsEqual(P1Wire.firmware.utf8) else { finish(failure: true); return }
            stage = .ready
            pump()
        } else if stage == .ready && characteristic.uuid == Self.notifyID {
            let owned = engine.ownsResistance
            engine.receive(value, at: now)
            if owned && !engine.ownsResistance && !engine.failed {
                UserDefaults.standard.removeObject(forKey: Self.unresolvedKey)
            }
            pump()
        }
    }

    func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        if peer === peripheral && stage == .ready { pump() }
    }

    func peripheral(_ peripheral: CBPeripheral, didModifyServices invalidatedServices: [CBService]) {
        if peer === peripheral && invalidatedServices.contains(where: { $0.uuid == Self.serviceID }) {
            channelFailure()
        }
    }
}
