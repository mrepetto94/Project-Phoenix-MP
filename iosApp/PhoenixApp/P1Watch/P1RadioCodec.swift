import Foundation

// v6 protocol shared with InnodigymP1Parser.kt. Wire length includes stuffing,
// CRC length doesn't. An ATT notification must contain exactly one frame.
enum P1Wire {
    static let firmware = "WLT3266_R22_V227.02.23"
    static func matches(name: String?, service: Bool, vendor: Data?) -> Bool {
        guard service, name?.lowercased() == "p1 max", let vendor, vendor.count == 8 else { return false }
        // CoreBluetooth includes the little-endian company ID. Kable strips it.
        return vendor.starts(with: [0x2f, 0x91, 0, 0x1f])
    }
    private static func crc<S: Sequence>(_ bytes: S) -> UInt16 where S.Element == UInt8 {
        var value: UInt16 = 0xffff
        for byte in bytes {
            value ^= UInt16(byte)
            for _ in 0..<8 {
                value = (value >> 1) ^ ((value & 1) == 0 ? 0 : 0xa327)
            }
        }
        return value
    }
    static func frame(_ command: [UInt8]) -> Data {
        precondition((1...100).contains(command.count))
        var packet: [UInt8] = [0xf5, UInt8(command.count + 6), 0] + command
        let check = crc(packet)
        packet.append(UInt8(truncatingIfNeeded: check))
        packet.append(UInt8(check >> 8))
        var data: [UInt8] = [0xf5, 0]
        for byte in packet.dropFirst(2) {
            if byte >= 0xf0 { data.append(0xf0); data.append(byte & 15) }
            else { data.append(byte) }
        }
        data.append(0xfa)
        data[1] = UInt8(data.count)
        return Data(data)
    }
    static func decode(_ data: Data) -> [UInt8]? {
        guard (7...255).contains(data.count) else { return nil }
        let bytes = Array(data)
        guard bytes.first == 0xf5, Int(bytes[1]) == bytes.count, bytes.last == 0xfa else { return nil }
        var packet: [UInt8] = [0xf5, 0]
        var escape = false
        for byte in bytes.dropFirst(2).dropLast() {
            if escape {
                guard byte < 16 else { return nil }
                packet.append(0xf0 | byte)
                escape = false
            } else if byte == 0xf0 {
                escape = true
            } else {
                guard byte < 0xf0 else { return nil }
                packet.append(byte)
            }
        }
        guard !escape, packet.count >= 6 else { return nil }
        packet[1] = UInt8(packet.count + 1)
        let check = crc(packet.dropLast(2))
        guard packet[packet.count - 2] == UInt8(truncatingIfNeeded: check),
              packet.last == UInt8(check >> 8) else { return nil }
        packet.append(0xfa)
        return packet
    }
    static let info = frame([1])
    static let status = frame([9,2])
    static let poll = frame([9,4])
    static let start = frame([5,4])
    static let stop = frame([5,2])
}

struct P1RadioSet: Equatable {
    let id: UUID
    let kg: Int?
    let reps: Int?
    let mode: String?
    let endedAt: Date
}

private struct P1RadioSample {
    let idle: Bool
    let moving: Bool
    let mode: String?
    let kg: Int?
    let first: Int
    let second: Int

    init?(_ packet: [UInt8]) {
        guard packet.count == 40, packet[3] == 9, packet[4] == 4 else { return nil }
        func word(_ position: Int) -> Int {
            Int(packet[position]) * 256 + Int(packet[position + 1])
        }
        idle = packet[5] == 2 && packet[6] == 2 && word(15) == 49 && word(17) == 49
        moving = packet[5] == 4 && packet[6] == 4
        switch packet[7] == packet[8] ? packet[7] : 0 {
        case 6: mode = "Standard"
        case 8: mode = "Eccentric"
        case 10: mode = "Chain"
        case 13: mode = "Speed"
        default: mode = nil
        }
        let load = word(11)
        kg = mode != nil && load == word(13) && (10...750).contains(load) && load % 10 == 0 ? load / 10 : nil
        first = word(19)
        second = word(21)
    }

    var standard: Int? {
        guard mode == "Standard", let kg, (2...10).contains(kg) else { return nil }
        return kg
    }
}

private struct P1RadioEffort {
    let origin: P1RadioSample
    var first = 0
    var second = 0
    var valid = true
    var end: Int64?
    var endedAt: Date?
    var reps: Int? {
        valid && first == second && (1...999).contains(first) ? first : nil
    }

    mutating func update(_ sample: P1RadioSample, idle: Bool, now: Int64) {
        let left = sample.first - origin.first, right = sample.second - origin.second
        valid = valid && left >= first && right >= second && max(left,right) <= 999
        first = left
        second = right
        if idle && end == nil {
            end = now
            endedAt = Date()
        }
    }
}

// All deadlines are absolute, in monotonic milliseconds including sleep.
// Exactly one reader. Neither an ATT write nor a control ACK is a measurement.
struct P1RadioEngine {
    private enum Request { case info, status, poll, stop }
    private enum Action { case configure(Int), start(trial: Bool) }
    private struct Intent {
        let action: Action
        let previous: Int
        let deadline: Int64
        let requiredPoll: Int
    }
    private struct Run {
        let kg: Int
        let trial: Bool
        let deadline: Int64
        let confirmation: Int64
        var confirmed = false
    }
    private var query: Request = .info
    private var outstanding: Request?
    private var responseDeadline: Int64 = 0
    private var writeAfter: Int64 = 0
    private var blockedSince: Int64?
    private var polls = 0
    private var intent: Intent?
    private var configuring: (kg: Int, deadline: Int64)?
    private var run: Run?
    private var stopping = false
    private var stopDeadline: Int64 = 0
    private var proofCandidate = false
    private var releaseOnly = false
    private var last: P1RadioSample?
    private var sampleTime: Int64?
    private var consecutiveIdle = 0
    private var baseline: P1RadioSample?
    private var effort: P1RadioEffort?
    private(set) var completed: P1RadioSet?
    private(set) var trialVerified = false
    private(set) var uncertain = false
    private(set) var failed = false

    var connected: Bool { last != nil && !failed }
    var idle: Bool { consecutiveIdle >= 2 && connected && run == nil && !stopping }
    var running: Bool { last?.moving == true && connected && !stopping }
    var trialRunning: Bool { running && run?.trial == true && run?.confirmed == true }
    var canStop: Bool {
        if case .start? = intent?.action { return true }
        return run != nil
    }
    var busy: Bool { intent != nil || configuring != nil || stopping || (run != nil && !running) }
    var settling: Bool { effort?.end != nil }
    // A wrist drop can end the link during the six-second counter window.
    // Keep the measured load only after bilateral idle. Require actual reps.
    var reviewOnDisconnect: P1RadioSet? {
        if let completed { return completed }
        guard let effort, let endedAt = effort.endedAt else { return nil }
        return P1RadioSet(id: UUID(), kg: effort.origin.kg, reps: nil,
                          mode: effort.origin.mode, endedAt: endedAt)
    }
    var kg: Int? { last?.kg }
    var mode: String? { last?.mode }
    var reps: Int? { effort?.reps ?? completed?.reps }
    var ownsResistance: Bool { run != nil }
    var ambiguous: Bool { uncertain || ownsResistance || (last != nil && last?.idle == false) }
    func fresh(at now: Int64) -> Bool {
        guard let sampleTime, connected else { return false }
        return (0...1300).contains(now - sampleTime)
    }
    private func ready(at now: Int64) -> Bool {
        idle && fresh(at: now) && !busy && last?.standard != nil &&
            effort == nil && completed == nil && !uncertain
    }
    func canStart(at now: Int64) -> Bool { ready(at: now) && trialVerified }
    func canTrial(at now: Int64) -> Bool { ready(at: now) && !trialVerified && kg == 2 }
    func canConfigure(at now: Int64) -> Bool { ready(at: now) && (trialVerified || (kg ?? 0) > 2) }

    mutating func consume(id: UUID) {
        if id == completed?.id { completed = nil }
    }
    mutating func cancelIntent() { intent = nil }

    mutating func configure(kg: Int, at now: Int64) -> Bool {
        guard canConfigure(at: now), let previous = last?.standard, kg != previous,
              (2...10).contains(kg), trialVerified || kg == 2 else { return false }
        intent = Intent(action: .configure(kg), previous: previous, deadline: now + 1400, requiredPoll: polls + 1)
        return true
    }
    mutating func start(kg: Int, trial: Bool, at now: Int64) -> Bool {
        guard (trial ? canTrial(at: now) : canStart(at: now)), kg == last?.standard else { return false }
        intent = Intent(action: .start(trial: trial), previous: kg, deadline: now + 1400, requiredPoll: polls + 1)
        return true
    }

    mutating func stop(at now: Int64, deliberate: Bool) {
        // A Stop arriving during the extra read or pacing cancels the intent.
        // No outstanding motor action survives. Never send control to a
        // manually operated machine on which the Watch has no live start.
        intent = nil
        guard let run, !stopping else { return }
        proofCandidate = deliberate && trialRunning && fresh(at: now) && now < run.deadline
        stopping = true
        stopDeadline = now + 900
        query = .stop
        outstanding = nil
        blockedSince = nil
        consecutiveIdle = 0
    }

    private mutating func fail(at now: Int64) {
        trialVerified = false
        intent = nil
        if run != nil && !stopping {
            releaseOnly = true
            stop(at: now, deliberate: false)
        } else {
            uncertain = ambiguous
            failed = true
        }
    }

    // Returns a command only at the actual write boundary. The caller never
    // buffers this command: a blocked peripheral must call next again later.
    mutating func next(at now: Int64, writable: Bool) -> Data? {
        if failed { return nil }
        if let intent, now >= intent.deadline { self.intent = nil }
        if stopping {
            if now >= stopDeadline {
                // Suspension can span both pacing and the pre-write timeout.
                // Only a still-unsent release on this same live link gets one
                // attempt on wake. A blocked writer or expired ACK is terminal.
                guard query == .stop, outstanding == nil, writable else {
                    fail(at: now)
                    return nil
                }
                blockedSince = nil
                releaseOnly = true
                proofCandidate = false
                trialVerified = false
            }
        } else if let run, now >= run.deadline {
            stop(at: now, deliberate: false)
        } else if let run, !run.confirmed && now >= run.confirmation {
            fail(at: now)
        } else if let configuring, now >= configuring.deadline {
            fail(at: now)
        } else if connected && !fresh(at: now) {
            fail(at: now)
        }
        if failed { return nil }
        if outstanding != nil && now >= responseDeadline { fail(at: now) }
        guard !failed, outstanding == nil, now >= writeAfter else { return nil }
        // A late peripheralIsReady callback can beat a delayed timeout task.
        // Honor the original deadline even if the writer is writable again.
        if let blockedSince, now - blockedSince >= 900 {
            fail(at: now)
            if failed { return nil }
        }
        guard writable else {
            if blockedSince == nil { blockedSince = now }
            return nil
        }
        blockedSince = nil
        writeAfter = now + 300
        if let action = intent, polls >= action.requiredPoll {
            intent = nil
            if ready(at: now), action.previous == last?.standard {
                switch action.action {
                case .configure(let kg):
                    configuring = (kg, now + 2500)
                    consecutiveIdle = 0
                    return P1Wire.frame([5,6,0,UInt8(kg * 10)])
                case .start(let trial):
                    guard trial == !trialVerified else { fail(at: now); return nil }
                    run = Run(kg: action.previous, trial: trial, deadline: now + (trial ? 10000 : 180000),
                              confirmation: now + 2500)
                    consecutiveIdle = 0
                    return P1Wire.start
                }
            }
        }
        outstanding = query
        switch query {
        case .info: responseDeadline = now + 5000; return P1Wire.info
        case .status: responseDeadline = now + 5000; return P1Wire.status
        case .poll: polls += 1; responseDeadline = now + 900; return P1Wire.poll
        case .stop: responseDeadline = now + 900; stopDeadline = responseDeadline; return P1Wire.stop
        }
    }

    mutating func receive(_ value: Data, at now: Int64) {
        guard !failed, let pending = outstanding else { return }
        guard now < responseDeadline, !stopping || now < stopDeadline else { fail(at: now); return }
        guard let packet = P1Wire.decode(value) else { return }
        switch pending {
        case .info:
            guard packet.count == 31 && packet[3] == 1 else { return }
            guard packet[4] == 0, packet[5] == 31, packet[16] == 6 else { fail(at: now); return }
            query = .status
        case .status:
            guard packet.count == 15 && packet[3] == 9 && packet[4] == 2 else { return }
            query = .poll
        case .stop:
            // Ignore every late reply until the matching Stop ACK. Idle has
            // to be obtained from a subsequent explicit telemetry request.
            guard packet.count == 10 && packet[3...6].elementsEqual([0xd0,5,2,0]) else { return }
            stopDeadline = now + 2500
            query = .poll
        case .poll:
            guard let sample = P1RadioSample(packet) else { return }
            if connected && !fresh(at: now) {
                if !stopping { fail(at: now); return }
                proofCandidate = false
                releaseOnly = true
            }
            accept(sample, at: now)
        }
        outstanding = nil
    }

    private mutating func accept(_ sample: P1RadioSample, at now: Int64) {
        last = sample
        sampleTime = now
        consecutiveIdle = sample.idle ? min(2, consecutiveIdle + 1) : 0
        if let intent, !sample.idle || sample.standard != intent.previous { self.intent = nil }
        if let configuring {
            if now >= configuring.deadline || !sample.idle { fail(at: now); return }
            if sample.standard == configuring.kg { self.configuring = nil }
        }
        if let active = run {
            if stopping {
                if sample.standard != active.kg {
                    proofCandidate = false
                    releaseOnly = true
                }
                guard consecutiveIdle == 2 else { return }
                if releaseOnly {
                    // A timeout or load mismatch invalidated this run. Do not
                    // authorize another start or clear the persisted warning.
                    run = nil
                    uncertain = true
                    trialVerified = false
                    failed = true
                    return
                }
                if proofCandidate && active.trial { trialVerified = true }
                run = nil
                stopping = false
                proofCandidate = false
                if active.trial {
                    baseline = sample
                    return
                }
            } else if sample.standard != active.kg ||
                        (!active.confirmed && now >= active.confirmation) ||
                        (active.confirmed && !sample.idle && !sample.moving) {
                fail(at: now)
                return
            } else if now >= active.deadline || (active.confirmed && sample.idle) {
                stop(at: now, deliberate: false)
                return
            } else if sample.moving {
                run?.confirmed = true
            }
            // Keep the pre-write counters through motor ramp-up. Only a
            // matching, bilateral running sample can open a recorded set.
            if active.trial || run?.confirmed == false { return }
        }
        observe(sample, at: now)
    }

    private mutating func observe(_ sample: P1RadioSample, at now: Int64) {
        if sample.moving && effort == nil && completed == nil, let baseline {
            effort = P1RadioEffort(origin: baseline)
            self.baseline = nil
        }
        if var current = effort {
            if sample.moving && current.end != nil {
                // A new effort before late counter settlement invalidates both.
                effort = nil
                baseline = nil
                return
            }
            if sample.moving && (sample.mode != current.origin.mode || sample.kg != current.origin.kg) {
                effort = nil
                baseline = nil
                return
            }
            current.update(sample, idle: idle, now: now)
            if let end = current.end, let endedAt = current.endedAt, now - end >= 6000 {
                completed = P1RadioSet(id: UUID(), kg: current.origin.kg, reps: current.reps,
                                       mode: current.origin.mode, endedAt: endedAt)
                effort = nil
            } else {
                effort = current
            }
        }
        if sample.idle && consecutiveIdle == 2 && effort == nil { baseline = sample }
        else if !sample.idle && effort == nil { baseline = nil }
    }
}

extension P1RadioEngine {
    // Radio callbacks normally drive all work. Schedule one wake for the next
    // deadline or write slot rather than spinning a timer while the wrist rests.
    func wakeDelay(at now: Int64) -> Int64 {
        var next = outstanding == nil ? max(writeAfter, now + 1) : responseDeadline
        if let blockedSince { next = blockedSince + 900 }
        if stopping { next = min(next, stopDeadline) }
        else {
            if let run { next = min(next, run.deadline, run.confirmed ? run.deadline : run.confirmation) }
            if let sampleTime { next = min(next, sampleTime + 1301) }
            if let configuring { next = min(next, configuring.deadline) }
        }
        if let intent { next = min(next, intent.deadline) }
        return max(1, next - now)
    }
}
