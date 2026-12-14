import SwiftUI

@main struct CrownApp: App {
    var body: some Scene { WindowGroup { DialHost() } }
}

private struct DialHost: View {
    @State private var kg = 8
    @State private var mode = 0
    @State private var editing = false
    @State private var epoch = 0
    @State private var options = false
    @State private var phase = ProcessInfo.processInfo.arguments.contains("-workout") ? 1 : 0
    private let modes = ["Standard","Eccentrica","Catena","Velocità"]

    private func switchField() {
        editing.toggle()
        epoch += 1
    }

    private var dial: P1Dial {
        let modeField = editing
        let stamp = epoch
        var d = P1Dial(series: "Serie 1", title: modes[mode], value: String(kg),
                       detail: modeField ? "Scelta " + modes[mode] : "Peso " + String(kg),
                       fraction: Double(kg)/75, action: .button("Imposta", "checkmark"), perform: {})
        d.version = stamp
        d.menu = { options = true; epoch += 1 }
        d.mode = switchField
        if modeField { d.weight = switchField }
        if !options {
            d.crown = .init(value: Double(modeField ? mode : kg), range: modeField ? (0...3) : (2...75),
                            forMode: modeField) { reading in
                guard stamp == epoch, modeField == editing, !options else { return }
                if modeField { mode = Int(reading.rounded()) } else { kg = Int(reading.rounded()) }
            }
        }
        return d
    }

    var body: some View {
        Group {
            switch phase {
            case 1:
                P1Dial(series: "Serie 1/2", title: "Standard", value: "20",
                       detail: "Squat", unit: "kg/cavo", exercise: "Squat", goal: 10, action: .button("Imposta", "checkmark"),
                       menu: { options = true }, mode: switchField,
                       crown: .init(value: 20, range: 2...75, forMode: false, change: { _ in })) {
                    phase = 2
                }
            case 2:
                P1Dial(series: "Serie 1/2", title: "Standard", value: "20",
                       detail: "", unit: "kg/cavo", exercise: "Squat", goal: 10, action: .start(20),
                       menu: { options = true }, mode: switchField,
                       crown: .init(value: 20, range: 2...75, forMode: false, change: { _ in })) {
                    phase = 3
                }
            case 3:
                P1Dial(series: "Serie 1/2", title: "Squat", value: "7", suffix: "/10",
                       detail: "20 kg/cavo", fraction: 0.7, action: .stop) { phase = 4 }
            case 4:
                P1Dial(series: "Serie 1", title: "Recupero", value: "1:20",
                       detail: "Squat × 10", fraction: 2.0/3, action: .skip,
                       menu: { options = true }) { phase = 2 }
            default: dial
            }
        }.sheet(isPresented: $options) { Button("Chiudi") { options = false } }
    }
}
