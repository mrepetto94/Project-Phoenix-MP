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
    @State private var pressing = false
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
        d.pressing = $pressing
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
        dial.sheet(isPresented: $options) { Button("Chiudi") { options = false } }
    }
}
