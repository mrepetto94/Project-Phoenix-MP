import SwiftUI
import shared

/// The controller lives inside the existing training route. Disconnecting it
/// revokes its capabilities, even while SwiftUI dismisses a confirmation.
@available(iOS 26.0, *)
@MainActor
final class PhoneRenderer: NSObject, @preconcurrency P1PhoneRenderer {
    private let radio = P1DirectRadio()
    private var owner: P1PhoneLink?
    private var revision = UUID().uuidString

    override init() {
        super.init()
        radio.onChange = { [weak self] in self?.publish() }
        NotificationCenter.default.addObserver(self, selector: #selector(resign),
            name: UIApplication.willResignActiveNotification, object: nil)
    }

    @objc private func resign() {
        revision = UUID().uuidString
        radio.suspendIntents()
        if radio.canStop { radio.stop() }
    }

    func open(link: P1PhoneLink) {
        guard owner == nil, !radio.busy, !radio.canStop else {
            link.report(data: ["failed": "1"])
            return
        }
        owner = link
        if !radio.uncertain && !radio.connected && !radio.connecting { radio.connect() }
        publish()
    }

    func release(link: P1PhoneLink) {
        guard owner === link else { return }
        revision = UUID().uuidString
        owner = nil
        radio.disconnect()
    }

    func command(link: P1PhoneLink, action: String, revision: String, value: String) {
        guard owner === link else { return }
        if action == "stop" { radio.stop(); return }
        guard UIApplication.shared.applicationState == .active else { return }
        if action == "idle" { radio.clearUncertainty(); return }
        guard self.revision == revision, radio.idle, !radio.uncertain else { return }
        let parts = value.components(separatedBy: "|")
        guard parts.count == 2, let kg = Int(parts[1]),
              P1Wire.range(forMode: parts[0])?.contains(kg) == true else { return }
        switch action {
        case "apply": radio.configure(kg: kg, mode: parts[0])
        case "play": radio.start(kg: kg, mode: parts[0])
        default: return
        }
    }

    private func publish() {
        guard let owner else { return }
        revision = UUID().uuidString
        if let set = radio.completed {
            var data = ["end": String(Int64(set.endedAt.timeIntervalSince1970 * 1000))]
            data["mode"] = set.mode
            data["kg"] = set.kg.map(String.init)
            data["count"] = set.reps.map(String.init)
            if set.provisionalReps { data["provisional"] = "1" }
            if owner.review(data: data) { radio.consume(id: set.id) }
        }
        var fields = ["revision": revision]
        fields["mode"] = radio.mode
        fields["kg"] = radio.kg.map(String.init)
        fields["count"] = radio.reps.map(String.init)
        if radio.provisionalReps { fields["provisional"] = "1" }
        if radio.connected { fields["linked"] = "1" }
        if radio.idle { fields["idle"] = "1" }
        if radio.busy || radio.settling || radio.canStop { fields["busy"] = "1" }
        if radio.running { fields["running"] = "1" }
        if radio.canConfigure { fields["apply"] = "1" }
        if radio.canStart { fields["play"] = "1" }
        if radio.canStop { fields["stop"] = "1" }
        if radio.failed { fields["failed"] = "1" }
        if radio.uncertain { fields["uncertain"] = "1" }
        owner.report(data: fields)
    }

    func makePhone() -> UIViewController {
        let host = UIHostingController(rootView: PhoneWorkout(model: PhoneModel()))
        host.view.backgroundColor = .black
        return host
    }

    func updatePhone(controller: UIViewController, page: P1PhonePage?) {
        guard let model = (controller as? UIHostingController<PhoneWorkout>)?.rootView.model else { return }
        guard let page else { model.disconnect(); return }
        controller.view.backgroundColor = .black
        (controller as? UIHostingController<PhoneWorkout>)?.safeAreaRegions = page.fields["page"] == "home" ? [] : .all
        model.display(fields: page.fields, sets: page.schedule,
                      actions: Set(PhoneModel.actions.filter { page.allows(action: $0) })) {
            page.send(action: $0, value: $1)
        }
    }
}
