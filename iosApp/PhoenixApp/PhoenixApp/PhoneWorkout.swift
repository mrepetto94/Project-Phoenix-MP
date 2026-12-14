import SwiftUI

@available(iOS 26.0, *)
@MainActor final class PhoneModel: ObservableObject {
    typealias Fields = [String: String]
    static let actions = [
        "connect", "library", "options", "close", "idle", "manual", "retry",
        "play", "apply", "stop", "record", "extend", "skip", "finish", "swap",
        "duo", "solo", "guest", "free", "plan", "refresh", "live", "copy", "paste", "routine",
        "count", "weight", "save", "retrySave", "discard"
    ]
    struct State: Equatable {
        let values: Fields
        let sets: [Fields]
        let allowed: Set<String>
        subscript(_ key: String) -> String { values[key] ?? "" }
        func has(_ key: String) -> Bool { allowed.contains(key) }
        var identity: String { ["page", "person", "index", "revision"].map { self[$0] }.joined(separator: "|") }
    }

    @Published private(set) var state = State(values: [:], sets: [], allowed: [])
    private var dispatch: ((String, String) -> Void)?

    func display(fields: Fields, sets: [Fields], actions: Set<String>, handler: @escaping (String, String) -> Void) {
        let next = State(values: fields, sets: sets, allowed: actions)
        dispatch = handler
        if next != state { state = next }
    }

    func disconnect() { dispatch = nil }

    func perform(_ action: String, _ value: String, from source: State) {
        guard state.has(action), source.has(action) else { return }
        if action != "stop" {
            guard source.identity == state.identity else { return }
            if ["apply", "play", "save"].contains(action) && source != state { return }
        }
        dispatch?(action, value)
    }
}

@available(iOS 26.0, *)
struct PhoneWorkout: View {
    @ObservedObject var model: PhoneModel

    var body: some View {
        PhoneFace(model: model, s: model.state)
            .id(model.state.identity)
            .preferredColorScheme(.dark)
            .environment(\.colorScheme, .dark)
            .fontDesign(.rounded)
    }
}

@available(iOS 26.0, *)
private struct PhoneFace: View {
    let model: PhoneModel
    let s: PhoneModel.State
    @State private var selected: Int?
    @State private var confirmation = ""
    @Environment(\.accessibilityReduceTransparency) private var opaque
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.scenePhase) private var scene
    @FocusState private var input: String?
    private var page: String { s["page"] }
    private var index: Int { Int(s["index"]) ?? 0 }
    private var total: Int { Int(s["total"]) ?? s.sets.count }
    private var measured: Int? { Int(s["kg"]) }
    @State private var chosenMode: String?
    @State private var editingKG = false
    private var mode: String { chosenMode ?? (P1Wire.modes.contains(s["wireMode"]) ? s["wireMode"] : "Standard") }
    private var limits: ClosedRange<Int> { P1Wire.range(forMode: mode)! }
    private var setting: Int { selected ?? (mode == s["wireMode"] ? measured : nil) ?? P1Wire.presetKG(forMode: mode)! }
    private var payload: String { "\(mode)|\(setting)" }
    private var matches: Bool { measured == setting && mode == s["wireMode"] }
    private var ready: Bool { s.has("play") && matches }
    private func title(_ value: String) -> String {
        ["Eccentric": "Eccentrica", "Chain": "Catena", "Speed": "Velocità"][value] ?? "Standard"
    }
    private var unit: String {
        switch mode {
        case "Eccentric": "kg al ritorno/cavo"
        case "Chain", "Speed": "kg max/cavo"
        default: "kg/cavo"
        }
    }
    private var accent: Color {
        switch page {
        case "rest": return .cyan
        case "active", "confirm", "complete": return .green
        case "lost", "failed": return .red
        default: return ready ? .green : .orange
        }
    }
    private func send(_ action: String, _ value: String = "") {
        if action == "stop" || UIApplication.shared.applicationState == .active { model.perform(action, value, from: s) }
    }

    var body: some View {
        VStack(spacing: 0) {
            header
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    switch page {
                    case "home": home
                    case "menu": options
                    case "active": live
                    case "confirm": review
                    case "rest": recovery
                    case "next": setup
                    case "complete": finished
                    case "": EmptyView()
                    default: connection
                    }
                    if s.has("swap") {
                        let time = Int(s["otherRest"]) ?? 0
                        capsule("Passa a \(s["other"])" + (time > 0 ? " · " + clock(time) : ""), "person.2.fill", "swap")
                    }
                    if s.has("finish") {
                        Button("Termina allenamento") { confirmation = "finish" }
                            .foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 48)
                    }
                }
                .padding(.vertical, 16)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .scrollDismissesKeyboard(.interactively)
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize)
            footer.padding(.vertical, 10)
        }
        .padding(.horizontal, 20)
        .frame(maxWidth: 620, maxHeight: .infinity)
        .frame(maxWidth: .infinity)
        .background {
            Color.black
            if !opaque {
                RadialGradient(colors: [accent.opacity(0.21), .clear], center: .bottomTrailing,
                               startRadius: 0, endRadius: 430)
            }
        }
        .tint(accent)
        .foregroundStyle(.white)
        .onChange(of: scene) { if scene != .active { confirmation = ""; input = nil } }
        .confirmationDialog("Conferma", isPresented: Binding(
            get: { !confirmation.isEmpty }, set: { if !$0 { confirmation = "" } }
        ), presenting: confirmation) { choice in
            switch choice {
            case "finish":
                Button("Termina e salva") { send("finish") }
            default:
                Button("Scarta serie", role: .destructive) { send("discard") }
            }
            Button("Annulla", role: .cancel) {}
        } message: { choice in
            Text(choice == "finish" ? "Salvare le serie completate e chiudere l’allenamento?" : "Eliminare la serie appena eseguita?")
        }
    }

    private var header: some View {
        HStack(spacing: 12) {
            Label(page == "home" ? "P1 Max" : (s["name"].isEmpty ? "P1 Max" : s["name"]),
                  systemImage: page == "active" ? "figure.strengthtraining.traditional" : "dumbbell.fill")
                .font(.headline).foregroundStyle(accent).lineLimit(2)
            Spacer(minLength: 0)
            if s.has("options") { symbol("Opzioni", "ellipsis", "options") }
            if s.has("library") { symbol("Routine e cronologia", "list.bullet", "library") }
            if s.has("close") { symbol("Chiudi", "xmark", "close") }
        }
        .padding(.vertical, 7)
    }

    private func symbol(_ name: String, _ icon: String, _ action: String) -> some View {
        Button { send(action) } label: {
            Image(systemName: icon).frame(width: 46, height: 46)
        }.buttonStyle(.glass).buttonBorderShape(.circle).accessibilityLabel(name)
    }
    private func capsule(_ name: String, _ icon: String, _ action: String, tint: Color? = nil) -> some View {
        let button = Button { send(action) } label: {
            Label(name, systemImage: icon).font(.headline)
                .frame(maxWidth: .infinity, minHeight: 44)
        }.buttonBorderShape(.capsule)
        return Group {
            if let tint { button.buttonStyle(.glassProminent).tint(tint).foregroundStyle(tint == .red ? .white : .black) }
            else { button.buttonStyle(.glass) }
        }
    }
    private func headline(_ text: String) -> some View {
        Text(text).font(.largeTitle.bold()).fixedSize(horizontal: false, vertical: true)
            .accessibilityAddTraits(.isHeader)
    }
    private func digit(_ text: String, size: CGFloat = 94, color: Color = .white) -> some View {
        Text(text).font(.system(size: size, weight: .bold, design: .rounded))
            .monospacedDigit().tracking(-size * 0.045).foregroundStyle(color)
            .lineLimit(1).minimumScaleFactor(0.46)
            .contentTransition(reduceMotion ? .identity : .numericText())
            .animation(reduceMotion ? nil : .snappy(duration: 0.18), value: text)
    }
    private func reading(_ value: String, _ unit: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            digit(value)
            Text(unit).font(.title2.weight(.medium)).foregroundStyle(.secondary)
        }.accessibilityElement(children: .combine)
    }
    private var step: some View {
        VStack(alignment: .leading, spacing: 8) {
            let prefix = [s["person"], s["warmup"] == "1" ? "Riscaldamento" : "Serie"]
                .filter { !$0.isEmpty }.joined(separator: " · ")
            Text("\(prefix) \(index + 1)" + (total > 0 ? " di \(total)" : ""))
                .font(.headline).foregroundStyle(accent)
            headline(s["exercise"].isEmpty ? "Serie libera" : s["exercise"])
        }
    }
    private var prescription: some View {
        VStack(alignment: .leading, spacing: 8) {
            let details = [s["body"] == "1" ? "Corpo libero" : (s["target"].isEmpty ? "" : "\(s["target"]) kg/cavo"),
                           s["goal"].isEmpty ? "" : "\(s["goal"]) rip.",
                           s["rir"].isEmpty ? "" : "RIR \(s["rir"])"].filter { !$0.isEmpty }
            if !details.isEmpty {
                Text("Obiettivo").font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
                Text(details.joined(separator: " · ")).font(.title3.bold())
            }
            if !s["setup"].isEmpty { Text(s["setup"]).foregroundStyle(.secondary) }
        }
    }
    private var receipt: some View {
        VStack(alignment: .leading, spacing: 5) {
            if !s["last"].isEmpty {
                Label("Serie salvate · \(index)", systemImage: "checkmark.circle.fill")
                    .foregroundStyle(.green).font(.headline)
                Text(s["last"]).foregroundStyle(.secondary)
            }
        }
    }
    private func clock(_ seconds: Int) -> String { String(format: "%d:%02d", seconds / 60, seconds % 60) }
    private func ring(_ fraction: Double, _ icon: String) -> some View {
        ZStack {
            Circle().stroke(accent.opacity(0.18), lineWidth: 7)
            Circle().trim(from: 0, to: max(0, min(1, fraction)))
                .stroke(accent, style: StrokeStyle(lineWidth: 7, lineCap: .round)).rotationEffect(.degrees(-90))
            Image(systemName: icon).font(.title2.bold()).foregroundStyle(accent)
        }.frame(width: 68, height: 68).padding(5).accessibilityHidden(true)
    }
    private var home: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(Date.now.formatted(.dateTime.locale(Locale(identifier: "it_IT")).weekday(.wide).day().month(.wide)).capitalized)
                .font(.headline).foregroundStyle(.secondary)
            if total == 0 {
                headline("Allenamento libero")
                Text("Connetti la P1 Max per registrare le serie. Trovi le routine nel menu in alto.")
                    .foregroundStyle(.secondary)
            } else {
                headline(s["name"])
                HStack {
                    VStack(alignment: .leading, spacing: 5) {
                        Text(index == 0 ? "Prima serie" : "Riprendi · \(index + 1) di \(total)")
                            .font(.headline).foregroundStyle(accent)
                        Text(s["exercise"]).font(.title2.bold())
                    }
                    Spacer()
                    ring(Double(index) / Double(total), "dumbbell.fill")
                }.padding(.top, 10)
                prescription
                Divider().padding(.vertical, 5)
                Text("Scheda · \(total) serie").font(.headline)
                ForEach(runs, id: \.lowerBound) { range in
                    let row = s.sets[range.lowerBound]
                    let done = index >= range.upperBound
                    HStack(spacing: 12) {
                        Image(systemName: done ? "checkmark.circle.fill" : range.contains(index) ? "circle.inset.filled" : "circle")
                            .foregroundStyle(done ? Color.green : range.contains(index) ? accent : .secondary)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(row["exercise"] ?? "").font(.headline)
                            let kg = row["target"].map { "\($0) kg/cavo" } ?? (row["body"] == "1" ? "Corpo libero" : "")
                            let goal = row["goal"].map { "\(range.count) × \($0)" } ?? "\(range.count) serie"
                            Text([goal, kg, row["warmup"] == "1" ? "Riscaldamento" : ""].filter { !$0.isEmpty }.joined(separator: " · "))
                                .monospacedDigit().foregroundStyle(.secondary)
                        }
                    }.padding(.vertical, 4).accessibilityElement(children: .combine)
                }
            }
        }
    }
    private var runs: [Range<Int>] {
        var result: [Range<Int>] = []
        for i in s.sets.indices {
            if i > 0 && ["exercise", "target", "goal", "body", "warmup", "rir", "setup"].allSatisfy({ s.sets[i][$0] == s.sets[i-1][$0] }),
               let last = result.popLast() { result.append(last.lowerBound..<(i+1)) }
            else { result.append(i..<(i+1)) }
        }
        return result
    }

    @State private var guestName: String?
    @ViewBuilder private var options: some View {
        if s.has("solo") {
            capsule("Torna al mio turno", "person.fill", "solo")
        } else {
            if s.has("refresh") || s["syncing"] == "1" {
                headline("Daily Coach")
                if !s["sync"].isEmpty { Text(s["sync"]).foregroundStyle(.secondary) }
                if s.has("refresh") {
                    capsule(s["paired"] == "1" ? "Sincronizza" : "Collega Daily Coach", "arrow.triangle.2.circlepath", "refresh")
                } else { ProgressView() }
            }
            Toggle("Attività in tempo reale", isOn: Binding(get: { s["live"] == "1" },
                set: { send("live", $0 ? "1" : "0") })).font(.headline)
            Divider()
            if s.has("duo") {
                TextField("Nome ospite", text: Binding(get: { guestName ?? s["guest"] },
                    set: { guestName = String($0.prefix(24)) }))
                    .focused($input, equals: "guest").padding().background(.white.opacity(0.09), in: .capsule)
                Button { send("duo", guestName ?? s["guest"]) } label: {
                    Label("Allenati in due", systemImage: "person.2.fill").frame(maxWidth: .infinity, minHeight: 44)
                }.buttonStyle(.glass)
            }
            if s.has("guest") { capsule("Passa a \(s["guest"])", "person.fill", "guest") }
            Text("Le serie dell’ospite restano separate dal tuo diario.").foregroundStyle(.secondary)
            Divider()
            if s.has("free") { capsule("Allenamento libero", "dumbbell.fill", "free") }
            if s.has("plan") { capsule(s["plan"], "calendar", "plan") }
            if s.has("paste") { capsule("Importa dagli appunti", "doc.on.clipboard", "paste") }
            if s.has("copy") { capsule("Copia ultima seduta", "doc.on.doc", "copy") }
            if !s["feedback"].isEmpty { Text(s["feedback"]).foregroundStyle(accent) }
            ForEach(s.sets.indices, id: \.self) { i in
                let row = s.sets[i]
                Button { send("routine", row["id"] ?? "") } label: {
                    Text(row["name"] ?? "").frame(maxWidth: .infinity, minHeight: 44)
                }.buttonStyle(.glass)
            }
        }
    }

    @ViewBuilder private var setup: some View {
        step
        if s.has("apply") || s.has("play") {
            HStack {
                Picker("Modalità", selection: Binding(get: { mode }, set: { chosenMode = $0; selected = nil })) {
                    ForEach(P1Wire.modes, id: \.self) { Text(title($0)).tag($0) }
                }.pickerStyle(.menu).buttonStyle(.glass).disabled(!s.has("apply"))
                Spacer()
                Stepper("Carico", value: Binding(get: { setting }, set: { selected = $0 }), in: limits)
                    .labelsHidden().disabled(!s.has("apply"))
            }
            Button { editingKG = true } label: {
                reading(String(setting), unit)
            }.buttonStyle(.plain).disabled(!s.has("apply"))
                .accessibilityHint("Scegli il carico").sheet(isPresented: $editingKG) {
                    VStack {
                        Text("\(title(mode)) · \(unit)").font(.headline)
                        Picker("Carico", selection: Binding(get: { setting }, set: { selected = $0 })) {
                            ForEach(limits, id: \.self) { Text("\($0) kg").tag($0) }
                        }.pickerStyle(.wheel)
                        Button("Fine") { editingKG = false }.buttonStyle(.glassProminent)
                    }.presentationDetents([.medium])
                }
            if !matches, let measured {
                Text("Sulla P1 Max · \(s["mode"]) · \(measured) kg/cavo").foregroundStyle(.orange)
            }
        } else if let measured { reading(String(measured), unit) }
        prescription
        if s.has("apply"), let target = Int(s["target"]),
           P1Wire.range(forMode: "Standard")?.contains(target) == true,
           target != setting || mode != "Standard" {
            Button("Usa obiettivo · Standard \(target) kg") {
                chosenMode = "Standard"; selected = target
            }.buttonStyle(.glass)
        }
        if s["missed"] == "1" { Text("Serie non rilevata. Registrala a mano.").foregroundStyle(.orange) }
        if s["manual"] != "1" && s["body"] != "1" && !s.has("apply") && !ready {
            Label("In attesa della P1 Max", systemImage: "antenna.radiowaves.left.and.right")
                .foregroundStyle(.secondary)
        }
        receipt
        if s.has("retry") { capsule("Riconnetti P1 Max", "antenna.radiowaves.left.and.right", "retry") }
        if s.has("record") && s["manual"] != "1" && s["body"] != "1" {
            Button("Registra a mano") { send("record") }.frame(minHeight: 46)
        }
    }

    @ViewBuilder private var live: some View {
        step
        VStack(alignment: .leading, spacing: 10) {
            Label("In corso", systemImage: "waveform.path.ecg").foregroundStyle(.green).font(.headline)
            HStack(alignment: .firstTextBaseline) {
                digit(s["count"].isEmpty ? "–" : s["count"], size: 132)
                Text(s["goal"].isEmpty ? "rip." : "/ \(s["goal"])").font(.largeTitle.bold()).foregroundStyle(.secondary)
            }.accessibilityElement(children: .combine)
            if s["provisional"] == "1" { Text("Conteggio provvisorio").foregroundStyle(.orange) }
            if let goal = Double(s["goal"]), goal > 0 {
                ProgressView(value: min(1, (Double(s["count"]) ?? 0) / goal)).tint(.green)
            }
            if let kg = measured { Text("\(kg) \(unit) · \(s["mode"])").font(.title2.bold()) }
        }
        if !s.has("stop") { Label("Usa lo Stop della P1 Max", systemImage: "stop.circle").foregroundStyle(.red) }
    }

    @ViewBuilder private var recovery: some View {
        VStack(alignment: .leading, spacing: 2) {
            Label("Recupero", systemImage: "timer").font(.title2.bold()).foregroundStyle(.cyan)
            HStack {
                let left = Int(s["seconds"]) ?? 0
                digit(clock(left), size: 82, color: .cyan)
                Spacer(minLength: 4)
                ring(Double(left) / Double(max(1, Int(s["duration"]) ?? 1)), "timer")
            }
        }
        receipt
        Divider()
        step
        prescription
        if s.has("record") { Button("Registra a mano") { send("record") }.frame(minHeight: 48) }
        if s.has("retry") { capsule("Riconnetti P1 Max", "antenna.radiowaves.left.and.right", "retry") }
    }

    private func entry(_ name: String, _ key: String) -> some View {
        TextField(name, text: Binding(get: { model.state[key] }, set: { send(key, $0) }))
            .multilineTextAlignment(.center).keyboardType(.numberPad)
            .font(.largeTitle.bold().monospacedDigit()).focused($input, equals: key)
            .padding(.vertical, 10).background(.white.opacity(0.1), in: RoundedRectangle(cornerRadius: 18))
            .accessibilityLabel(name)
    }
    @ViewBuilder private var review: some View {
        step
        if s.has("weight") {
            Text("Peso per cavo in kg").font(.headline)
            entry("kg per cavo", "weight")
        } else if let kg = measured { Text("\(kg) \(unit) · \(s["mode"])").font(.title2.bold()) }
        if s["saving"] == "1" { ProgressView("Salvataggio…") }
        else if s.has("retrySave") {
            Text("Serie non salvata").foregroundStyle(.red)
            capsule("Riprova", "arrow.clockwise", "retrySave")
        } else {
            VStack(alignment: .leading, spacing: 10) {
                Text("Ripetizioni eseguite").font(.headline)
                let n = Int(s["count"]) ?? 0
                HStack(spacing: 12) {
                    ForEach([-1, 1], id: \.self) { delta in
                        if delta == 1 { entry("Ripetizioni", "count") }
                        Button { send("count", String(n + delta)) } label: {
                            Image(systemName: delta < 0 ? "minus" : "plus").frame(width: 44, height: 44)
                        }
                        .buttonBorderShape(.circle).buttonStyle(.glass)
                        .disabled(!(1...999).contains(n + delta))
                        .accessibilityLabel(delta < 0 ? "Togli una ripetizione" : "Aggiungi una ripetizione")
                    }
                }
            }
            VStack(alignment: .leading, spacing: 10) {
                Text("Ripetizioni in riserva").font(.title2.bold())
                Text(s["settling"] == "1" ? "Attendo il conteggio finale." : "Tocca il RIR per salvare.")
                    .foregroundStyle(.secondary)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: typeSize.isAccessibilitySize ? 86 : 48))], spacing: 8) {
                    ForEach(["0", "1", "2", "3", "4+"], id: \.self) { rir in
                        Button { input = nil; send("save", rir) } label: {
                            Text(rir).font(.title3.bold()).frame(maxWidth: .infinity, minHeight: 48)
                        }.buttonStyle(.glassProminent)
                            .tint(s["queued"] == rir ? .green : .white.opacity(0.14))
                            .accessibilityLabel("RIR \(rir)").disabled(!s.has("save"))
                    }
                }
                Button("Salva senza RIR") { send("save") }.disabled(!s.has("save")).frame(minHeight: 48)
            }
            if s.has("discard") {
                Button("Scarta serie", role: .destructive) { confirmation = "discard" }.frame(minHeight: 48)
            }
        }
    }
    @ViewBuilder private var finished: some View {
        Image(systemName: "checkmark.circle.fill").font(.largeTitle).foregroundStyle(.green)
        headline("Allenamento completato")
        receipt
    }
    @ViewBuilder private var connection: some View {
        if page == "lost" {
            headline("Verifica l’arresto")
            Text("Usa lo Stop fisico e controlla che i cavi siano fermi prima di continuare.")
            capsule("La macchina è ferma", "checkmark", "idle")
        } else if page == "failed" {
            headline("P1 Max non collegata")
            Text("Controlla Bluetooth e verifica che la macchina sia libera.").foregroundStyle(.secondary)
            capsule("Riprova", "arrow.clockwise", "retry", tint: .orange)
            capsule("Registra a mano", "pencil", "manual")
        } else {
            ProgressView().controlSize(.large)
            headline(page == "search" ? "Cerco P1 Max" : "Verifico la P1 Max")
            if s["linked"] == "1" { Text("Tieni a portata lo Stop fisico.").foregroundStyle(.secondary) }
        }
    }
    @ViewBuilder private var footer: some View {
        if s.has("stop") {
            capsule("Stop", "stop.fill", "stop", tint: .red)
        } else if input != nil {
            Button("Fine") { input = nil }.frame(maxWidth: .infinity, minHeight: 46).buttonStyle(.glass)
        } else if page == "home" {
            capsule("Connetti P1 Max", "antenna.radiowaves.left.and.right", "connect", tint: .orange)
        } else if page == "rest" {
            HStack(spacing: 12) {
                capsule("Salta", "forward.end.fill", "skip")
                capsule("+15 s", "plus.circle", "extend")
            }
        } else if page == "next" && (ready || s.has("apply")) {
            // Keep the start circle out of the Apply target, including during readback.
            HStack(spacing: 16) {
                if ready {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Avvia serie").font(.title2.bold())
                        Text("\(setting) \(unit)").foregroundStyle(.secondary)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    Button { send("play", payload) } label: {
                        Image(systemName: "play.fill").font(.title.bold()).frame(width: 64, height: 64)
                    }.buttonStyle(.glassProminent).buttonBorderShape(.circle).tint(.green)
                        .foregroundStyle(.black).accessibilityLabel("Avvia a \(setting) kg per cavo")
                } else {
                    Button { send("apply", payload) } label: {
                        Label("Imposta \(setting) kg/cavo", systemImage: "checkmark")
                            .font(.headline).frame(maxWidth: .infinity, minHeight: 50)
                    }.buttonStyle(.glass).disabled(matches)
                    Image(systemName: "play.fill").font(.title).frame(width: 84, height: 80)
                        .foregroundStyle(.tertiary).accessibilityHidden(true)
                }
            }
        } else if page == "next" && (s["manual"] == "1" || s["body"] == "1") {
            capsule("Serie finita", "checkmark", "record", tint: .green)
        } else if page == "complete" && s.has("close") { capsule("Fine", "checkmark", "close", tint: .green) }
    }
}
