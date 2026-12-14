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
    // P1 Max manual pp. 7–10: per-cable kg. Eccentric is the return
    // resistance, Chain and Speed set a ceiling. Defaults are not limits.
    private static let presets: [(name: String, code: UInt8, kg: Int, range: ClosedRange<Int>)] = [
        ("Standard", 6, 2, 2...75), ("Eccentric", 8, 10, 6...75),
        ("Chain", 10, 15, 10...75), ("Speed", 13, 20, 10...75)
    ]
    static func range(forMode mode: String) -> ClosedRange<Int>? {
        presets.first { $0.name == mode }?.range
    }
    static let modes = presets.map { $0.name }
    static func presetKG(forMode mode: String) -> Int? {
        presets.first { $0.name == mode }?.kg
    }
    fileprivate static func mode(_ code: UInt8) -> String? {
        presets.first { $0.code == code }?.name
    }
    fileprivate static func code(_ mode: String) -> UInt8? {
        presets.first { $0.name == mode }?.code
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
    var provisionalReps = false
}

// A recognized load is not necessarily writable or remotely startable.
// Only these complete pairs may be endpoints of an idle configuration.
private struct P1RadioSetting: Equatable {
    let mode: String
    let code: UInt8
    let kg: Int

    init?(mode: String, kg: Int) {
        guard let code = P1Wire.code(mode),
              P1Wire.range(forMode: mode)?.contains(kg) == true else { return nil }
        self.mode = mode
        self.code = code
        self.kg = kg
    }

    var command: Data {
        let load = kg * 10
        return P1Wire.frame([5,code,UInt8(load >> 8),UInt8(truncatingIfNeeded: load)])
    }
}

private struct P1RadioSample {
    let idle: Bool
    let moving: Bool
    let released: Bool
    let parked: Bool
    let leftOut: Bool
    let rightOut: Bool
    let mode: String?
    let kg: Int?
    let first: Int
    let second: Int

    init?(_ packet: [UInt8]) {
        guard packet.count == 40, packet[3] == 9, packet[4] == 4 else { return nil }
        func word(_ position: Int) -> Int {
            Int(packet[position]) * 256 + Int(packet[position + 1])
        }
        let unloaded = word(15) == 49 && word(17) == 49
        released = packet[5] == 2 && packet[6] == 2
        idle = released && unloaded
        moving = packet[5] == 4 && packet[6] == 4
        // Raw v6 bilateral excursion, signed velocity and power. Only
        // classify docked cables within the low-noise range seen at rest.
        func magnitude(_ i: Int) -> Int { abs(Int(Int16(bitPattern: UInt16(word(i))))) }
        leftOut = (150...5000).contains(word(25))
        rightOut = (150...5000).contains(word(27))
        parked = moving && unloaded && word(25) <= 8 && word(27) <= 8 &&
            magnitude(29) <= 16 && magnitude(31) <= 16 &&
            magnitude(33) <= 2 && magnitude(35) <= 2
        mode = packet[7] == packet[8] ? P1Wire.mode(packet[7]) : nil
        let load = word(11)
        kg = mode != nil && load == word(13) && (10...750).contains(load) && load % 10 == 0 ? load / 10 : nil
        first = word(19)
        second = word(21)
    }

    var setting: P1RadioSetting? {
        guard let mode, let kg else { return nil }
        return P1RadioSetting(mode: mode, kg: kg)
    }

}

private struct P1RadioEffort {
    let origin: P1RadioSample
    var first = 0
    var second = 0
    var valid = true
    var end: Int64?
    var endedAt: Date?
    // Counters are per cable and cumulative. In the P1 recordings one
    // side can update a poll earlier; do not blink out the previous rep.
    var paired: Int? {
        valid && first == second && (1...999).contains(first) ? first : nil
    }
    var live: Int? {
        guard valid else { return nil }
        if let paired { return paired }
        if first > 0 && second == 0 && extendedLeft && !extendedRight { return first }
        if second > 0 && first == 0 && extendedRight && !extendedLeft { return second }
        return min(first, second)
    }
    var provisional: Bool { !valid || first != second }
    private(set) var extendedLeft = false
    private(set) var extendedRight = false
    private(set) var parkedSince: Int64?
    var bothExtended: Bool { extendedLeft && extendedRight }

    mutating func update(_ sample: P1RadioSample, idle: Bool, now: Int64) {
        let left = sample.first - origin.first, right = sample.second - origin.second
        let changed = left != first || right != second
        valid = valid && left >= first && right >= second && max(left,right) <= 999
        first = left
        second = right
        if sample.moving {
            extendedLeft = extendedLeft || sample.leftOut
            extendedRight = extendedRight || sample.rightOut
        }
        if sample.parked && !changed && paired != nil && bothExtended && end == nil {
            if parkedSince == nil { parkedSince = now }
        } else {
            parkedSince = nil
        }
        if idle && end == nil {
            end = now
            endedAt = Date()
        }
    }

    func result(interrupted: Bool) -> P1RadioSet? {
        guard let endedAt else { return nil }
        let estimate = live.flatMap { $0 > 0 ? $0 : nil }
        return P1RadioSet(id: UUID(), kg: origin.kg, reps: estimate, mode: origin.mode,
                          endedAt: endedAt, provisionalReps: interrupted || provisional)
    }

}

// All deadlines are absolute, in monotonic milliseconds including sleep.
// Exactly one reader. Neither an ATT write nor a control ACK is a measurement.
struct P1RadioEngine {
    private static let progressTimeout: Int64 = 180_000
    private static let parkedInterval: Int64 = 30_000
    private enum Request { case info, status, poll, configure, start, stop }
    private enum Action { case configure(P1RadioSetting), start(trial: Bool) }
    private struct Intent {
        let action: Action
        let previous: P1RadioSetting
        let deadline: Int64
        let requiredPoll: Int
    }
    private struct Run {
        let setting: P1RadioSetting
        let trial: Bool
        var deadline: Int64
        let confirmation: Int64
        var lastProgress = 0
        var panelReleaseDeadline: Int64?
        var confirmed = false
    }
    private var query: Request = .info
    private var outstanding: Request?
    private var responseDeadline: Int64 = 0
    private var writeAfter: Int64 = 0
    private var blockedSince: Int64?
    private var polls = 0
    private var intent: Intent?
    private var configuring: (source: P1RadioSetting, target: P1RadioSetting, deadline: Int64)?
    private var stableSetting = false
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
    private var reviews: [P1RadioSet] = []
    var completed: P1RadioSet? { reviews.first }
    // Proof belongs to one mode on this live connection. An observed mode
    // change, asymmetric sample or loss of the session cancels it.
    private var verifiedMode: String?
    var trialVerified: Bool { verifiedMode != nil && verifiedMode == last?.setting?.mode }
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
    // Never invent finality at disconnect. A measured count from a released
    // set can still be offered for explicit confirmation on the review page.
    var reviewsOnDisconnect: [P1RadioSet] {
        guard let pending = effort?.result(interrupted: true) else { return reviews }
        return reviews + [pending]
    }
    var reviewOnDisconnect: P1RadioSet? { reviewsOnDisconnect.first }
    var kg: Int? { last?.kg }
    var mode: String? { last?.mode }
    var reps: Int? {
        if let effort { return effort.live }
        return completed?.reps
    }
    var provisionalReps: Bool { effort?.provisional ?? completed?.provisionalReps ?? false }
    var ownsResistance: Bool { run != nil }
    var ambiguous: Bool { uncertain || ownsResistance || (last != nil && last?.idle == false) }
    func fresh(at now: Int64) -> Bool {
        guard let sampleTime, connected else { return false }
        return (0...1300).contains(now - sampleTime)
    }
    func canConfigure(at now: Int64) -> Bool {
        idle && stableSetting && fresh(at: now) && !busy && effort == nil && completed == nil && !uncertain
    }

    private func permits(_ target: P1RadioSetting, at now: Int64) -> Bool {
        // This action configures an idle pair only. It cannot start a
        // motor or validate the separate, mode-specific Stop trial.
        canConfigure(at: now) && last?.setting != target
    }

    func canConfigure(kg: Int, mode: String = "Standard", at now: Int64) -> Bool {
        guard let target = P1RadioSetting(mode: mode, kg: kg) else { return false }
        return permits(target, at: now)
    }

    func canStart(at now: Int64) -> Bool { canConfigure(at: now) && trialVerified }
    func canTrial(at now: Int64) -> Bool {
        guard canConfigure(at: now), !trialVerified, let pair = last?.setting else { return false }
        return pair.kg == P1Wire.range(forMode: pair.mode)?.lowerBound
    }

    mutating func consume(id: UUID) {
        if id == completed?.id { reviews.removeFirst() }
    }
    mutating func cancelIntent() { intent = nil }

    mutating func configure(kg: Int, mode: String = "Standard", at now: Int64) -> Bool {
        guard let target = P1RadioSetting(mode: mode, kg: kg), permits(target, at: now),
              let previous = last?.setting else { return false }
        intent = Intent(action: .configure(target), previous: previous, deadline: now + 1400, requiredPoll: polls + 1)
        return true
    }
    mutating func start(kg: Int, mode: String = "Standard", trial: Bool, at now: Int64) -> Bool {
        guard (trial ? canTrial(at: now) : canStart(at: now)),
              let previous = last?.setting, previous.kg == kg, previous.mode == mode else { return false }
        intent = Intent(action: .start(trial: trial), previous: previous, deadline: now + 1400, requiredPoll: polls + 1)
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
        verifiedMode = nil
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
                verifiedMode = nil
            }
        } else if let until = run?.panelReleaseDeadline, now >= until {
            fail(at: now)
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
            if action.previous == last?.setting {
                switch action.action {
                case .configure(let target):
                    guard permits(target, at: now) else { fail(at: now); return nil }
                    if action.previous.mode != target.mode { verifiedMode = nil }
                    configuring = (action.previous, target, now + 2500)
                    consecutiveIdle = 0
                    stableSetting = false
                    outstanding = .configure
                    responseDeadline = now + 900
                    return target.command
                case .start(let trial):
                    guard (trial ? canTrial(at: now) : canStart(at: now)) else { fail(at: now); return nil }
                    run = Run(setting: action.previous, trial: trial, deadline: now + (trial ? 10000 : Self.progressTimeout),
                              confirmation: now + 2500)
                    consecutiveIdle = 0
                    outstanding = .start
                    responseDeadline = now + 900
                    return P1Wire.start
                }
            }
        }
        outstanding = query
        switch query {
        case .info: responseDeadline = now + 5000; return P1Wire.info
        case .status: responseDeadline = now + 5000; return P1Wire.status
        case .poll: polls += 1; responseDeadline = now + 900; return P1Wire.poll
        case .start, .configure: fail(at: now); return nil // A configuration can never be replayed as a poll.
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
            // Pin the observed P1 Max capabilities, including 750/20/10
            // in tenths of a kg, on top of the GATT firmware check.
            guard packet[4] == 0, packet[5] == 31,
                  packet[11...16].elementsEqual([2,238,0,20,10,6]) else { fail(at: now); return }
            query = .status
        case .status:
            guard packet.count == 15 && packet[3] == 9 && packet[4] == 2 else { return }
            query = .poll
        case .configure:
            guard let configuring, packet.count == 10,
                  packet[3...5].elementsEqual([0xd0,5,configuring.target.code]) else { return }
            guard packet[6] == 0 else { fail(at: now); return }
            // The acknowledgement identifies the mode only. Poll again for
            // bilateral idle and the requested kg before leaving busy state.
            query = .poll
        case .start:
            // A positive reply permits polling, never confirmation. Both
            // cables must subsequently be active at the requested setting.
            guard packet.count == 10, packet[3...5].elementsEqual([0xd0,5,4]) else { return }
            guard packet[6] == 0 else { fail(at: now); return }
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
        let setting = sample.setting
        stableSetting = sample.idle && consecutiveIdle > 0 && setting != nil && setting == last?.setting
        if setting?.mode != verifiedMode { verifiedMode = nil }
        last = sample
        sampleTime = now
        consecutiveIdle = sample.idle ? min(2, consecutiveIdle + 1) : 0
        if let intent, !sample.idle || setting != intent.previous { self.intent = nil }
        if let configuring {
            guard now < configuring.deadline, sample.idle,
                  setting == configuring.source || setting == configuring.target else {
                fail(at: now)
                return
            }
            if stableSetting && setting == configuring.target { self.configuring = nil }
        }
        if let active = run {
            if stopping {
                if setting != active.setting {
                    proofCandidate = false
                    releaseOnly = true
                }
                guard consecutiveIdle == 2 else { return }
                if releaseOnly {
                    // A timeout or load mismatch invalidated this run. Do not
                    // authorize another start or clear the persisted warning.
                    run = nil
                    uncertain = true
                    verifiedMode = nil
                    failed = true
                    return
                }
                if proofCandidate && active.trial { verifiedMode = active.setting.mode }
                run = nil
                stopping = false
                proofCandidate = false
                if active.trial {
                    baseline = sample
                    return
                }
            } else if setting != active.setting ||
                        (!active.confirmed && now >= active.confirmation) ||
                        (active.confirmed && !sample.released && !sample.moving) ||
                        (active.panelReleaseDeadline != nil && !sample.released) {
                fail(at: now)
                return
            } else if active.confirmed && sample.released {
                // A panel or accessory Stop switches both phases before the
                // load necessarily falls. Retain Stop ownership until two
                // unloaded readings, without echoing a second motor command.
                if let until = active.panelReleaseDeadline, now >= until {
                    fail(at: now)
                    return
                }
                if run?.panelReleaseDeadline == nil { run?.panelReleaseDeadline = now + 2500 }
                if consecutiveIdle == 2 {
                    run = nil
                    if active.trial { baseline = sample }
                }
            } else if now >= active.deadline {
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
        if let current = effort, current.end != nil,
           sample.moving || (sample.idle && sample.setting != current.origin.setting) {
            // The machine may be started manually before late counters
            // settle. Never apply the new effort's first tick to the old set.
            if let set = current.result(interrupted: true) { reviews.append(set) }
            effort = nil
        }
        if sample.moving && effort == nil, let baseline {
            effort = P1RadioEffort(origin: baseline)
            self.baseline = nil
        }
        if var current = effort {
            if sample.moving && (sample.mode != current.origin.mode || sample.kg != current.origin.kg) {
                effort = nil
                baseline = nil
                return
            }
            let previousCount = current.paired ?? 0
            current.update(sample, idle: idle, now: now)
            if sample.moving, var active = run, active.confirmed, !active.trial, !stopping,
               current.bothExtended, let count = current.paired {
                // Real activity renews the safety watchdog. A stuck phase,
                // a timer tick or holding the weight cannot renew it.
                if count > previousCount && count > active.lastProgress {
                    active.lastProgress = count
                    active.deadline = now + Self.progressTimeout
                    run = active
                }
                // A recorded mid-set return lasted ~20 s. Only consider
                // a sustained unloaded, stationary return of BOTH cables
                // after a bilateral rep, never a target count or pause alone.
                if let since = current.parkedSince, now - since >= Self.parkedInterval {
                    stop(at: now, deliberate: false)
                }
            }
            if let end = current.end, now - end >= 6000, let set = current.result(interrupted: false) {
                reviews.append(set)
                effort = nil
            } else {
                effort = current
            }
        }
        // Retain the most recent released counters even during settlement.
        // A second activation may begin less than six seconds later.
        if sample.idle && consecutiveIdle == 2 { baseline = sample }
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
            if let until = run?.panelReleaseDeadline { next = min(next, until) }
            if let sampleTime { next = min(next, sampleTime + 1301) }
            if let configuring { next = min(next, configuring.deadline) }
        }
        if let intent { next = min(next, intent.deadline) }
        return max(1, next - now)
    }
}
