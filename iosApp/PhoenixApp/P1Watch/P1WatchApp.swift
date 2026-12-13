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

    var body: some View {
        VStack(spacing: 4) {
            if link.canStop {
                Button {
                    link.perform("stop", token: snapshot.token)
                } label: {
                    Label("Stop", systemImage: "stop.fill").font(.title3.bold())
                        .frame(maxWidth: .infinity, minHeight: 38)
                }
                .buttonStyle(.borderedProminent)
                .tint(.red)
                .disabled(link.pending == "stop")
            }
            if !snapshot.online {
                if link.checkStop {
                    Text("Usa l’arresto fisico sulla P1 Max.").foregroundStyle(.orange).bold()
                }
                if snapshot["phase"] == "offline" {
                    Image(systemName: "iphone").font(.title2)
                    Text("Apri Phoenix").font(.headline)
                } else {
                    Image(systemName: "iphone.slash").font(.title2)
                    Text("iPhone non collegato").font(.headline)
                }
                Text("Controlla la sessione in Phoenix sull’iPhone.").font(.footnote)
            } else if snapshot.phase == "warning" {
                Text("Verifica la P1 Max").font(.headline)
                Text("Usa l’arresto fisico.").foregroundStyle(.orange).bold()
            } else if snapshot["preflight"] == "1" {
                StopCheck(link: link, snapshot: snapshot)
                    .id(snapshot.token)
            } else if link.canStop || snapshot.phase == "active" || snapshot.phase == "busy" {
                if snapshot.phase == "active" {
                    Text(verbatim: snapshot["reps"].isEmpty ? "–" : snapshot["reps"])
                        .font(.largeTitle.bold()).monospacedDigit()
                    Text("Ripetizioni").font(.caption)
                } else { ProgressView() }
                if snapshot.phase == "busy" && !link.canStop {
                    Text(verbatim: snapshot["hint"].isEmpty ? "Controlla l’iPhone" : snapshot["hint"])
                        .font(.footnote)
                } else if !link.canStop || link.rejected || link.pending == "stop" {
                    Text("Se continua, usa l’arresto fisico.").font(.footnote).foregroundStyle(.orange)
                }
            } else if snapshot.phase == "done" {
                Image(systemName: "checkmark.circle.fill").font(.largeTitle).foregroundStyle(.mint)
                Text("Seduta conclusa").bold()
            } else if snapshot.phase == "review" {
                Review(link: link, snapshot: snapshot)
                    .id(snapshot.token + ":" + snapshot["reps"])
            } else if snapshot.phase == "rest" {
                let now = Date.now
                Text(verbatim: snapshot["exercise"]).font(.headline).lineLimit(1)
                if !snapshot["target"].isEmpty {
                    Text(verbatim: snapshot["target"]).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                }
                if snapshot.deadline > now {
                    Text(timerInterval: now...snapshot.deadline, countsDown: true, showsHours: false)
                        .font(.largeTitle.bold()).monospacedDigit().foregroundStyle(.mint)
                        .frame(maxWidth: .infinity)
                } else {
                    Text("0:00").font(.largeTitle.bold()).monospacedDigit()
                }
                Button("Salta recupero") {
                    link.perform("skip", token: snapshot.token)
                }
                .disabled(link.pending != nil)
            } else if snapshot.phase == "idle" {
                Preparation(link: link, snapshot: snapshot)
                    .id(snapshot.token + ":" + snapshot["kg"])
            } else {
                Text("Controlla l’iPhone")
            }
            if link.rejected && snapshot.online {
                Text("Comando non confermato").font(.caption2).foregroundStyle(.orange)
            }
        }
        .multilineTextAlignment(.center)
        .privacySensitive()
        .minimumScaleFactor(0.75)
        .task(id: scenePhase) {
            let visible = scenePhase == .active
            link.foreground(visible)
            guard visible else { return }
            while !Task.isCancelled {
                // Poll a little faster only while awaiting the active cue.
                let waiting = link.state["preflight"] == "1" && link.canStop && !link.state.checkRunning
                do { try await Task.sleep(for: .milliseconds(waiting ? 250 : 1000)) } catch { return }
                link.tick()
            }
        }
        .onDisappear { link.foreground(false) }
    }
}

private struct StopCheck: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot
    @State private var pressing = false

    var body: some View {
        if link.pending == "stop" || (link.canStop && link.rejected) ||
            (snapshot.phase == "active" && !link.canStop) {
            Text("Se continua, usa l’arresto fisico.").font(.footnote).foregroundStyle(.orange)
        } else if snapshot.checkRunning {
            Text("Ora premi Stop").font(.headline)
        } else if link.canStop || link.pending != nil {
            ProgressView()
            if link.canStop { Text("Attendi la vibrazione").font(.footnote) }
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
            Text("Tieni per avviare · 2 kg/cavo")
                .lineLimit(2)
                .font(.callout.bold())
                .frame(maxWidth: .infinity, minHeight: 46)
                .background(.mint.opacity(pressing ? 0.50 : 0.20), in: Capsule())
                .contentShape(Capsule())
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Tieni premuto per confermare e avviare la prova.")
                .onLongPressGesture(minimumDuration: 1.2, maximumDistance: 16) {
                    link.perform("checkStart", token: snapshot.token)
                } onPressingChanged: { pressing = $0 }
        } else {
            Text("Verifica Stop").font(.headline)
            Text("Controlla l’iPhone.").font(.footnote)
        }
    }
}

private struct Preparation: View {
    @ObservedObject var link: P1Link
    let snapshot: P1Snapshot
    @State private var choice: Double?
    @State private var confirm = false
    @State private var pressing = false
    @FocusState private var focus: Bool

    var body: some View {
        VStack(spacing: 4) {
            Text(verbatim: snapshot["exercise"]).font(.headline).lineLimit(1)
            if !snapshot["target"].isEmpty {
                Text(verbatim: snapshot["target"]).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            }
            if snapshot.allows("enable") {
                Button("Abilita comandi") {
                    link.perform("enable", token: snapshot.token)
                }
                .buttonStyle(.borderedProminent).tint(.mint)
                .disabled(link.pending != nil)
            } else if let bounds = snapshot.limits {
                let value = choice.map { Int($0.rounded()) } ?? snapshot.kg ?? bounds.lowerBound
                let change = snapshot.kg != value
                let editable = snapshot.allows("load") && link.pending == nil
                let canStart = !change && snapshot.allows("start") && link.pending == nil && bounds.contains(value)
                HStack(alignment: .firstTextBaseline, spacing: 5) {
                    Text(verbatim: snapshot.kg == nil && !editable ? "–" : String(value))
                        .font(.largeTitle.bold()).monospacedDigit()
                        .foregroundStyle(change ? Color.mint : .primary)
                    Text("kg/cavo").font(.footnote)
                }
                .frame(maxWidth: .infinity, minHeight: 46)
                .focusable(editable)
                .focused($focus)
                .digitalCrownRotation(
                    Binding(get: { choice ?? Double(snapshot.kg ?? bounds.lowerBound) },
                            set: { if editable && !confirm && !pressing { choice = $0 } }),
                    from: Double(bounds.lowerBound), through: Double(bounds.upperBound), by: 1,
                    sensitivity: .medium, isContinuous: false, isHapticFeedbackEnabled: true
                )
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Chilogrammi per cavo")
                .accessibilityValue(String(value))
                .onChange(of: editable, initial: true) { _, enabled in focus = enabled }
                .onChange(of: confirm) { _, showing in if !showing && editable { focus = true } }
                if link.pending != nil {
                    ProgressView()
                } else if change && editable {
                    Button("Conferma \(value) kg") {
                        link.perform("load", token: snapshot.token, kg: value)
                    }
                    .buttonStyle(.borderedProminent).tint(.mint)
                    .disabled(!bounds.contains(value))
                } else if canStart {
                    Label("Tieni per avviare", systemImage: "play.fill")
                        .font(.callout.bold())
                        .frame(maxWidth: .infinity, minHeight: 46)
                        .background(.mint.opacity(pressing ? 0.50 : 0.20), in: Capsule())
                        .contentShape(Capsule())
                        .accessibilityAddTraits(.isButton)
                        .onLongPressGesture(minimumDuration: 1.2, maximumDistance: 16) {
                            if canStart { confirm = true }
                        } onPressingChanged: { pressing = $0 }
                        .alert("Avvia a \(value) kg per cavo?", isPresented: $confirm) {
                            Button("Annulla", role: .cancel) {}
                            Button("Avvia") {
                                link.perform("start", token: snapshot.token, kg: value)
                            }
                        }
                } else if editable && !snapshot.allows("start") {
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
    @FocusState private var focus: Bool

    var body: some View {
        let count = correction.map { Int($0.rounded()) } ?? snapshot.reps ?? 0
        let editable = snapshot.allows("save") && link.pending == nil
        let valid = editable && (1...999).contains(count)
        VStack(spacing: 4) {
            Text("Ripetizioni").font(.caption)
            Text(verbatim: count > 0 ? String(count) : "–")
                .font(.largeTitle.bold()).monospacedDigit()
                .focusable(editable)
                .focused($focus)
                .digitalCrownRotation(
                    Binding(get: { Double(count) }, set: { if editable { correction = $0 } }),
                    from: 0, through: 999, by: 1, sensitivity: .low,
                    isContinuous: false, isHapticFeedbackEnabled: true
                )
                .onChange(of: editable, initial: true) { _, enabled in focus = enabled }
            if editable {
                Text("Quante ne restavano?").font(.caption)
                HStack(spacing: 3) {
                    ForEach(["0", "1", "2", "3", "4+"], id: \.self) { value in
                        Button {
                            link.perform("save", token: snapshot.token, reps: count, rir: value)
                        } label: {
                            Text(verbatim: value).bold().frame(maxWidth: .infinity, minHeight: 40)
                                .background(.mint.opacity(0.20), in: Capsule())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("RIR \(value)")
                    }
                }.disabled(!valid)
                Button("Salva senza RIR") {
                    link.perform("save", token: snapshot.token, reps: count)
                }.disabled(!valid)
            } else {
                Text("Verifica in corso…").font(.footnote)
            }
        }
    }
}
