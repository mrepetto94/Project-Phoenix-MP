import SwiftUI
import WatchKit

@main
struct P1WatchApp: App {
    var body: some Scene {
        WindowGroup { P1Wrist() }
    }
}

private struct P1Wrist: View {
    @StateObject private var link = P1Link()
    @Environment(\.scenePhase) private var scenePhase
    private var snapshot: P1Snapshot { link.state }
    private var interval: Int { scenePhase == .active ? link.pollMilliseconds : 0 }

    var body: some View {
        VStack(spacing: 4) {
            // Keep Stop in one place from first press through machine readback.
            // No scrolling, gesture recognizers or transitions on this button.
            if link.canStop {
                Button {
                    link.perform("stop", token: link.state.token)
                } label: {
                    Label("Stop", systemImage: "stop.fill")
                        .font(.title3.bold()).lineLimit(1)
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.borderedProminent).tint(.red)
                .layoutPriority(3)
            }
            content
            if link.rejected && snapshot.online && !link.canStop && snapshot.phase != "warning" {
                Text("Comando rifiutato").font(.caption).foregroundStyle(.orange)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: link.canStop ? .top : .center)
        .multilineTextAlignment(.center)
        .privacySensitive()
        .minimumScaleFactor(0.7)
        .onChange(of: scenePhase, initial: true) { _, phase in
            link.foreground(phase == .active)
        }
        .task(id: interval) {
            let delay = interval
            guard delay > 0 else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(for: .milliseconds(delay)) } catch { return }
                link.tick()
            }
        }
        .onDisappear { link.foreground(false) }
    }

    @ViewBuilder private var content: some View {
        if !snapshot.online {
            if link.checkStop {
                Text("Usa l’arresto fisico sulla P1 Max.").foregroundStyle(.orange).bold()
            } else if snapshot["phase"] == "offline" {
                Image(systemName: "iphone").font(.title2)
                Text("Apri Phoenix sull’iPhone").font(.headline)
            } else {
                Image(systemName: "iphone.slash").font(.title2)
                Text("iPhone non collegato").font(.headline)
                Text("Controlla Phoenix sull’iPhone.").font(.footnote).foregroundStyle(.secondary)
            }
        } else if snapshot.phase == "warning" {
            Text("Verifica la P1 Max").font(.headline)
            Text("Usa l’arresto fisico.").foregroundStyle(.orange).bold()
        } else if link.awaitingRelease || (link.canStop && link.rejected) {
            if link.awaitingRelease { Waiting("Arresto…") }
            Text("Se continua, usa l’arresto fisico.").foregroundStyle(.orange).bold()
        } else if snapshot.phase == "active" && !link.canStop {
            if snapshot.reps != nil { Reading(value: snapshot.reps, unit: "rip.") }
            Text("Se continua, usa l’arresto fisico.").foregroundStyle(.orange).bold()
        } else if snapshot["preflight"] == "1" {
            StopCheck(link: link, snapshot: snapshot).id(snapshot.token)
        } else if link.canStop || snapshot.phase == "active" {
            if snapshot.phase == "active" {
                Reading(value: snapshot.reps, unit: "rip.")
                Text(verbatim: snapshot["exercise"]).font(.headline).lineLimit(1)
                if let kg = snapshot.kg {
                    Text("\(kg) kg/cavo").font(.footnote).foregroundStyle(.secondary)
                }
            } else {
                Waiting("Avvio…")
            }
        } else if let kg = link.requestedKg {
            Waiting("Attendo la P1 Max")
            Reading(value: kg, unit: "kg/cavo", edited: true)
        } else if link.pending == "enable" {
            Waiting("Apro la verifica…")
        } else if link.saving {
            Waiting("Salvataggio…")
        } else if snapshot.allows("retrySave") {
            Text("Serie non salvata").font(.headline).foregroundStyle(.orange)
            Button("Riprova") {
                link.perform("retrySave", token: snapshot.token)
            }
            .buttonStyle(.borderedProminent).tint(.mint)
            .disabled(link.pending != nil)
            .accessibilityLabel("Riprova a salvare la serie")
        } else if link.pending == "skip" {
            Waiting("Prossima serie…")
        } else if snapshot.phase == "done" {
            Image(systemName: "checkmark.circle.fill").font(.largeTitle).foregroundStyle(.mint)
            Text("Seduta conclusa").font(.headline)
        } else if snapshot.phase == "review" {
            Review(link: link, snapshot: snapshot)
                .id(snapshot.token + ":" + snapshot["reps"])
        } else if snapshot.phase == "rest" {
            Recovery(link: link, snapshot: snapshot)
        } else if snapshot.phase == "idle" {
            Preparation(link: link, snapshot: snapshot)
                .id(snapshot.token + ":" + snapshot["kg"])
        } else if snapshot.phase == "busy" {
            Waiting(snapshot["hint"].isEmpty ? "Controlla l’iPhone" : snapshot["hint"])
        } else {
            Text("Controlla l’iPhone")
        }
    }
}

private struct Waiting: View {
    let title: String
    init(_ title: String) { self.title = title }

    var body: some View {
        HStack(spacing: 6) {
            ProgressView().controlSize(.small)
            Text(verbatim: title).font(.footnote).lineLimit(2)
        }
    }
}

// Same deliberate confirmation for a check and for a working set. The
// enclosing view is keyed by the live authorization token. A changed reading
// drops an in-flight gesture, and the link rechecks permission on completion.
private struct HoldToStart: View {
    let kg: Int
    @Binding var pressing: Bool
    let action: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    private let duration = 1.2

    var body: some View {
        Text("Tieni per avviare · \(kg) kg/cavo")
            .font(.callout.bold()).lineLimit(2)
            .frame(maxWidth: .infinity, minHeight: 46)
            .background {
                Capsule().fill(.mint.opacity(0.20))
                Capsule().fill(.mint.opacity(0.40))
                    .scaleEffect(x: pressing ? 1 : 0, anchor: .leading)
                    .animation(pressing && !reduceMotion ? .linear(duration: duration) : nil, value: pressing)
            }
            .clipShape(Capsule())
            .contentShape(Capsule())
            .accessibilityAddTraits(.isButton)
            .accessibilityHint("Tieni premuto per confermare il peso e avviare.")
            .onLongPressGesture(minimumDuration: duration, maximumDistance: 16) {
                action()
            } onPressingChanged: { pressing = $0 }
    }
}

private struct StopCheck: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot
    @State private var pressing = false

    var body: some View {
        if snapshot.checkRunning {
            Text("Ora premi Stop").font(.headline)
        } else if link.canStop {
            Waiting("Attendi la vibrazione")
        } else if link.pending != nil {
            Waiting("Attendo la P1 Max")
        } else if snapshot.allows("checkLoad") {
            Text("Verifica Stop").font(.headline)
            Button("Imposta 2 kg") {
                link.perform("checkLoad", token: snapshot.token)
            }
            .buttonStyle(.borderedProminent).tint(.mint)
            Text("Per cavo · senza avvio").font(.caption)
        } else if snapshot.allows("checkStart") {
            Text("Verifica Stop").font(.headline)
            Text("Stop fisico a portata?").font(.footnote)
            HoldToStart(kg: 2, pressing: $pressing) {
                link.perform("checkStart", token: snapshot.token)
            }
        } else {
            Text("Verifica Stop").font(.headline)
            Text("Controlla l’iPhone.").font(.footnote)
        }
    }
}

private struct Reading: View {
    let value: Int?
    let unit: String
    var edited = false

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 5) {
            Text(verbatim: value.map { String($0) } ?? "–")
                .font(.largeTitle.bold()).monospacedDigit()
                .foregroundStyle(edited ? Color.mint : Color.primary)
            Text(verbatim: unit).font(.footnote).foregroundStyle(.secondary)
        }
        .lineLimit(1)
    }
}

// One focus target per screen. Keep fractional turns until the number is
// displayed or submitted, and never transmit from the Crown binding itself.
private struct CrownReading: View {
    @Binding var choice: Double?
    let measured: Int?
    let bounds: ClosedRange<Int>
    let unit: String
    let label: String
    let editable: Bool
    var frozen = false
    @FocusState private var focused: Bool

    private var raw: Double { choice ?? Double(measured ?? bounds.lowerBound) }
    private var value: Int? { choice.map { Int($0.rounded()) } ?? measured }
    private var canEdit: Bool { editable && !frozen }

    var body: some View {
        HStack(spacing: 6) {
            Reading(value: value, unit: unit, edited: value != measured)
            if editable {
                Image(systemName: "digitalcrown.horizontal.arrow.clockwise")
                    .font(.footnote).foregroundStyle(.mint)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44)
        .contentShape(Rectangle())
        .focusable(editable)
        .focused($focused)
        .digitalCrownRotation(
            Binding(get: { raw }, set: { if canEdit { choice = $0 } }),
            from: Double(bounds.lowerBound), through: Double(bounds.upperBound), by: 1,
            sensitivity: .medium, isContinuous: false, isHapticFeedbackEnabled: true
        )
        .onTapGesture { if canEdit { focused = true } }
        .task(id: canEdit) {
            guard canEdit else { return }
            // Wait for the focusable node to mount, including after a confirmed change.
            await Task.yield()
            if !Task.isCancelled { focused = true }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: label))
        .accessibilityValue(Text(verbatim: value.map { String($0) } ?? "Non disponibile"))
        .accessibilityAdjustableAction { direction in
            guard canEdit else { return }
            let proposed = Int(raw.rounded()) + (direction == .increment ? 1 : -1)
            if bounds.contains(proposed) { choice = Double(proposed) }
        }
    }
}

private struct Exercise: View {
    let snapshot: P1Snapshot
    var body: some View {
        if !snapshot["exercise"].isEmpty {
            Text(verbatim: snapshot["exercise"]).font(.headline).lineLimit(1)
        }
        if !snapshot["target"].isEmpty {
            Text(verbatim: snapshot["target"]).font(.caption2)
                .foregroundStyle(.secondary).lineLimit(2).minimumScaleFactor(0.8)
                .accessibilityLabel(Text(verbatim: "Obiettivo " + snapshot["target"]))
        }
    }
}

private struct Preparation: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot
    @State private var choice: Double?
    @State private var pressing = false

    var body: some View {
        VStack(spacing: 4) {
            Exercise(snapshot: snapshot)
            if snapshot.allows("enable") {
                Button("Abilita comandi") {
                    link.perform("enable", token: snapshot.token)
                }
                .buttonStyle(.borderedProminent).tint(.mint)
                .disabled(link.pending != nil)
            } else if let bounds = snapshot.limits {
                let value = choice.map { Int($0.rounded()) } ?? snapshot.kg ?? bounds.lowerBound
                let change = snapshot.kg != value
                let editable = snapshot.allows("load") && snapshot["canConfirm"] != "1" && link.pending == nil
                let canStart = !change && snapshot.allows("start") && link.pending == nil && bounds.contains(value)
                CrownReading(choice: $choice, measured: snapshot.kg, bounds: bounds,
                             unit: "kg/cavo", label: "Chilogrammi per cavo", editable: editable,
                             frozen: pressing)
                if link.pending != nil {
                    Waiting("Attendo la P1 Max")
                } else if snapshot["canConfirm"] == "1" {
                    Text("Conferma sull’iPhone").font(.footnote)
                } else if change && editable {
                    Button("Conferma \(value) kg") {
                        link.perform("load", token: snapshot.token, kg: value)
                    }
                    .buttonStyle(.borderedProminent).tint(.mint)
                    .disabled(!bounds.contains(value)).layoutPriority(2)
                } else if canStart {
                    HoldToStart(kg: value, pressing: $pressing) {
                        guard canStart else { return }
                        link.perform("start", token: snapshot.token, kg: value)
                    }
                    .layoutPriority(2)
                } else if editable {
                    Text("Imposta il peso della scheda.").font(.footnote)
                } else {
                    Text(verbatim: snapshot["hint"].isEmpty ? "Controlla l’iPhone" : snapshot["hint"])
                        .font(.footnote).lineLimit(2)
                }
            } else {
                Text("Controlla l’iPhone")
            }
        }
    }
}

private struct Review: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot
    @State private var correction: Double?

    var body: some View {
        let count = correction.map { Int($0.rounded()) } ?? snapshot.reps ?? 0
        let editable = snapshot.allows("save") && link.pending == nil
        VStack(spacing: 3) {
            CrownReading(choice: $correction, measured: snapshot.reps, bounds: 0...999,
                         unit: "rip.", label: "Ripetizioni", editable: editable)
            if !editable {
                Waiting("Verifica della serie…")
            } else if !(1...999).contains(count) {
                Text("Gira la corona per indicare le ripetizioni.").font(.footnote)
            } else {
                Text("Salva con RIR").font(.caption).lineLimit(1)
                choices(["0", "1", "2"], reps: count)
                choices(["3", "4+", ""], reps: count)
            }
        }
    }

    private func choices(_ values: [String], reps: Int) -> some View {
        HStack(spacing: 4) {
            ForEach(values, id: \.self) { value in
                Button {
                    link.perform("save", token: snapshot.token, reps: reps, rir: value)
                } label: {
                    Text(verbatim: value.isEmpty ? "Senza" : value)
                        .font(value.isEmpty ? .caption.bold() : .headline)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background((value.isEmpty ? Color.secondary : Color.mint).opacity(0.2), in: Capsule())
                        .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(verbatim: value.isEmpty ? "Salva senza RIR" : "Salva con RIR \(value)"))
            }
        }
    }
}

private struct Recovery: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot

    var body: some View {
        let now = Date.now
        VStack(spacing: 3) {
            Text("Recupero").font(.caption).foregroundStyle(.secondary)
            Group {
                if snapshot.deadline > now {
                    Text(timerInterval: now...snapshot.deadline, countsDown: true, showsHours: false)
                } else {
                    Text("0:00")
                }
            }
            .font(.largeTitle.bold()).monospacedDigit().foregroundStyle(.mint)
            .lineLimit(1).frame(maxWidth: .infinity)
            Exercise(snapshot: snapshot)
            Button("Salta recupero") {
                link.perform("skip", token: snapshot.token)
            }
            .disabled(link.pending != nil)
            .layoutPriority(2)
        }
    }
}
