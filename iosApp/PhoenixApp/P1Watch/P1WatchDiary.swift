import Foundation

// Keep the wire model in sync with P1Coach.kt. A prescription is never an
// observation, including when the actual number of reps happens to match.
private enum P1DiaryField {
    static func identifier(_ value: String) -> Bool {
        value.range(of: #"^[A-Za-z0-9][A-Za-z0-9._:-]{0,95}\z"#, options: .regularExpression) != nil
    }

    static func label(_ value: String) -> Bool {
        value.utf16.count <= 100 && !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    static func rir(_ value: String?) -> Bool {
        guard let value else { return true }
        guard value.utf16.count <= 12,
              value.range(of: #"^(?:[0-9]|10)(?:[+]| *[-–] *(?:[0-9]|10))?\z"#,
                          options: .regularExpression) != nil else { return false }
        let bounds = value.replacingOccurrences(of: " ", with: "").split { $0 == "-" || $0 == "–" }
        if bounds.count == 2, let low = Int(bounds[0]), let high = Int(bounds[1]) { return low <= high }
        return true
    }
}

struct P1WatchSet: Codable, Equatable {
    let exercise: String
    let reps: Int?
    let kg: Int?
    let rest: Int
    let rir: String?
    let setup: String
    let bodyweight: Bool
    let warmup: Bool

    fileprivate var valid: Bool {
        P1DiaryField.label(exercise) && setup.utf16.count <= 100 &&
            (0...900).contains(rest) && P1DiaryField.rir(rir) &&
            (reps.map { (1...999).contains($0) } ?? true) &&
            (kg.map { !bodyweight && (1...75).contains($0) } ?? true)
    }
}

extension P1WatchSet {
    init(from decoder: Decoder) throws {
        let box = try decoder.container(keyedBy: CodingKeys.self)
        exercise = try box.decode(String.self, forKey: .exercise)
        reps = try box.decodeIfPresent(Int.self, forKey: .reps)
        kg = try box.decodeIfPresent(Int.self, forKey: .kg)
        rest = try box.contains(.rest) ? box.decode(Int.self, forKey: .rest) : 90
        rir = try box.decodeIfPresent(String.self, forKey: .rir)
        setup = try box.decodeIfPresent(String.self, forKey: .setup) ?? ""
        bodyweight = try box.contains(.bodyweight) ? box.decode(Bool.self, forKey: .bodyweight) : false
        warmup = try box.contains(.warmup) ? box.decode(Bool.self, forKey: .warmup) : false
    }
}

struct P1WatchPlan: Codable, Equatable {
    let date: String
    let id: String
    let name: String
    let sets: [P1WatchSet]

    fileprivate var valid: Bool {
        P1DiaryField.identifier(id) && P1DiaryField.label(name) &&
            (1...128).contains(sets.count) && sets.allSatisfy { $0.valid }
    }
}

struct P1WatchRecord: Codable, Equatable {
    let id: String
    let exercise: String
    let kg: Int?
    let reps: Int
    let rir: String?
    let mode: String
    let bodyweight: Bool
    let warmup: Bool
    let endedAtMs: Int64
    let setup: String

    fileprivate var valid: Bool {
        P1DiaryField.identifier(id) && P1DiaryField.label(exercise) && P1DiaryField.label(mode) &&
            (1...999).contains(reps) && P1DiaryField.rir(rir) && setup.utf16.count <= 100 &&
            endedAtMs > 0 && (bodyweight ? kg == nil : (1...75).contains(kg ?? 0))
    }

    // The Kotlin receiver expects explicit nulls for nullable measured fields.
    func encode(to encoder: Encoder) throws {
        var box = encoder.container(keyedBy: CodingKeys.self)
        try box.encode(id, forKey: .id)
        try box.encode(exercise, forKey: .exercise)
        try box.encode(kg, forKey: .kg)
        try box.encode(reps, forKey: .reps)
        try box.encode(rir, forKey: .rir)
        try box.encode(mode, forKey: .mode)
        try box.encode(bodyweight, forKey: .bodyweight)
        try box.encode(warmup, forKey: .warmup)
        try box.encode(endedAtMs, forKey: .endedAtMs)
        try box.encode(setup, forKey: .setup)
    }
}

private struct WatchWorkout: Codable, Equatable {
    let date: String
    let name: String
    let planId: String?
    let id: String
    var complete: Bool
    var sets: [P1WatchRecord]

    var valid: Bool {
        P1DiaryField.identifier(id) && P1DiaryField.label(name) &&
            (planId.map(P1DiaryField.identifier) ?? true) &&
            (1...128).contains(sets.count) && Set(sets.map(\.id)).count == sets.count &&
            sets.allSatisfy { $0.valid }
    }

    func matches(_ plan: P1WatchPlan) -> Bool {
        date == plan.date && planId == plan.id && name == plan.name && sets.count <= plan.sets.count &&
            zip(sets, plan.sets).allSatisfy { actual, target in
                actual.exercise == target.exercise && actual.bodyweight == target.bodyweight &&
                    actual.warmup == target.warmup && actual.setup == target.setup
            }
    }

    func encode(to encoder: Encoder) throws {
        var box = encoder.container(keyedBy: CodingKeys.self)
        try box.encode(date, forKey: .date)
        try box.encode(name, forKey: .name)
        try box.encode(planId, forKey: .planId)
        try box.encode(id, forKey: .id)
        try box.encode(complete, forKey: .complete)
        try box.encode(sets, forKey: .sets)
    }
}

private struct WatchReceipt: Decodable {
    let id: String
    let sets: Int
    let complete: Bool
}

// One local transaction includes both the visible state and the upload queue.
// The file contains no session keys and no Bluetooth permissions or commands.
@MainActor
final class P1WatchDiary {
    private struct State: Codable {
        var day: String
        var plan: P1WatchPlan?
        var log: WatchWorkout?
        var restEnd: Date?
        var finishedIDs: Set<String> = []
        var freeSelected = false
        var queue: [WatchWorkout] = []

        mutating func record(_ update: WatchWorkout) {
            log = update
            if update.complete {
                if let id = update.planId { finishedIDs.insert(id) }
                restEnd = nil
                freeSelected = false
            }
            if let i = queue.firstIndex(where: { $0.id == update.id }) {
                queue[i] = update
            } else {
                queue.append(update)
            }
        }
    }

    private let file: URL
    private let now: () -> Date
    private let encoder = JSONEncoder()
    private var state: State
    private(set) var storageUnavailable = false

    init(fileURL: URL? = nil, now: @escaping () -> Date = Date.init) {
        self.now = now
        file = fileURL ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("p1-watch-diary-v1.json")
        encoder.outputFormatting = [.sortedKeys]
        let day = Self.zurichDay(now())
        state = State(day: day)
        do {
            let saved = try JSONDecoder().decode(State.self, from: Data(contentsOf: file))
            guard saved.queue.allSatisfy({ $0.valid }), saved.log?.valid != false,
                  saved.plan?.valid != false, saved.plan.map({ $0.date == saved.day }) != false,
                  saved.log.map({ $0.date == saved.day }) != false else {
                storageUnavailable = true
                return
            }
            if let plan = saved.plan, let log = saved.log, !log.matches(plan) {
                storageUnavailable = true
                return
            }
            state = saved.day == day ? saved : State(day: day, queue: saved.queue)
        } catch let error as NSError where error.domain == NSCocoaErrorDomain && error.code == NSFileReadNoSuchFileError {
            // First use. Merely opening the Watch app writes no training data.
        } catch {
            // Never overwrite an inaccessible or corrupt journal with an empty one.
            storageUnavailable = true
        }
    }

    private static func zurichDay(_ date: Date) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Zurich")!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    var today: String { Self.zurichDay(now()) }
    var plan: P1WatchPlan? { state.plan }
    var planID: String? { plan?.id }
    var next: P1WatchSet? { !finished && index < count ? plan?.sets[index] : nil }
    var index: Int { state.log?.sets.count ?? 0 }
    var count: Int { plan?.sets.count ?? 0 }
    var finished: Bool { state.log?.complete == true }
    var last: P1WatchRecord? { state.log?.sets.last }
    var restEnd: Date? { state.restEnd }
    var latest: Data? { state.log.flatMap { try? encoder.encode($0) } }
    var hasPending: Bool { !state.queue.isEmpty }
    var pending: [Data] { state.queue.compactMap { try? encoder.encode($0) } }

    private func commit(_ updated: State) -> Bool {
        guard !storageUnavailable else { return false }
        do {
            try FileManager.default.createDirectory(at: file.deletingLastPathComponent(),
                                                    withIntermediateDirectories: true)
            try encoder.encode(updated).write(to: file, options: .atomic)
            state = updated
            return true
        } catch { return false }
    }

    // Only call from idle UI. An effort crossing midnight still belongs to
    // the workout under which the athlete began it.
    @discardableResult func refreshDay() -> Bool {
        let day = today
        if state.day == day { return !storageUnavailable }
        return commit(State(day: day, queue: state.queue))
    }

    @discardableResult func apply(_ data: Data) -> Bool {
        guard !storageUnavailable, data.count <= 262_144,
              let update = try? JSONDecoder().decode(P1WatchPlan.self, from: data),
              update.valid, update.date == today, update.date == state.day,
              !state.freeSelected, !state.finishedIDs.contains(update.id) else { return false }
        if update == plan { return true }
        guard index == 0 || finished else { return false }
        var updated = state
        updated.plan = update
        updated.log = nil
        updated.restEnd = nil
        return commit(updated)
    }

    @discardableResult func startFree() -> Bool {
        guard index == 0 || finished else { return false }
        var updated = state
        updated.plan = nil
        updated.log = nil
        updated.restEnd = nil
        updated.freeSelected = true
        return commit(updated)
    }

    @discardableResult func save(reps: Int, kg: Int?, rir: String?, mode: String = "Standard",
                                 endedAt: Date = Date()) -> Bool {
        guard !finished, !storageUnavailable, index < 128, plan == nil || next != nil else { return false }
        let target = next
        let bodyweight = target?.bodyweight == true
        let milliseconds = endedAt.timeIntervalSince1970 * 1_000
        guard milliseconds.isFinite, milliseconds >= 1, milliseconds < Double(Int64.max) else { return false }
        let record = P1WatchRecord(
            id: UUID().uuidString, exercise: target?.exercise ?? "Serie libera", kg: kg, reps: reps,
            rir: rir == "" ? nil : rir, mode: bodyweight ? "Bodyweight" : mode, bodyweight: bodyweight,
            warmup: target?.warmup ?? false, endedAtMs: Int64(milliseconds), setup: target?.setup ?? ""
        )
        guard record.valid else { return false }
        var log = state.log ?? WatchWorkout(date: state.day, name: plan?.name ?? "Serie libera",
                                            planId: planID, id: UUID().uuidString, complete: false, sets: [])
        log.sets.append(record)
        log.complete = log.sets.count == 128 || (plan != nil && log.sets.count == count)
        var updated = state
        let rest = target?.rest ?? 90
        updated.restEnd = rest > 0 ? endedAt.addingTimeInterval(TimeInterval(rest)) : nil
        updated.record(log)
        return commit(updated)
    }

    @discardableResult func skipRest() -> Bool {
        guard state.restEnd != nil else { return false }
        var updated = state
        updated.restEnd = nil
        return commit(updated)
    }

    @discardableResult func finish() -> Bool {
        guard var log = state.log, !log.complete, !log.sets.isEmpty else { return false }
        log.complete = true
        var updated = state
        updated.record(log)
        return commit(updated)
    }

    // A delayed response for a shorter prefix, or for an open session that
    // the athlete just ended, cannot acknowledge the current snapshot.
    @discardableResult func acknowledge(_ receipt: Data) -> Bool {
        guard receipt.count <= 4_096,
              let ack = try? JSONDecoder().decode(WatchReceipt.self, from: receipt),
              let i = state.queue.firstIndex(where: {
                  $0.id == ack.id && $0.sets.count == ack.sets && $0.complete == ack.complete
              }) else { return false }
        var updated = state
        updated.queue.remove(at: i)
        return commit(updated)
    }

    // Only the transport's trusted current owner can supply this receipt.
    // A completion from the phone is never queued as a new Watch workout.
    @discardableResult func importCompleted(_ data: Data) -> Bool {
        guard !storageUnavailable, !state.freeSelected, data.count <= 262_144,
              let log = try? JSONDecoder().decode(WatchWorkout.self, from: data),
              log.complete, log.valid, log.date == today, log.date == state.day,
              let id = log.planId else { return false }
        if let local = state.log { return local == log }
        if let plan, !log.matches(plan) { return false }
        var updated = state
        updated.log = log
        updated.finishedIDs.insert(id)
        updated.restEnd = nil
        return commit(updated)
    }
}
