import Foundation
import WatchConnectivity
import CryptoKit
import Security

// No bearer, BLE data or permissions are exchanged with the iPhone. A cached
// plan is only a seed before the first direct download from the notebook.
@MainActor
final class P1SoloCoach: NSObject, WCSessionDelegate {
    enum State: Equatable {
        case local, pending(String), linked, offline, unpaired, failed
    }
    private(set) var state: State = .local
    private(set) var syncing = false
    var onChange: (() -> Void)?
    var mayReplacePlan: (() -> Bool)?
    private let diary: P1WatchDiary
    private let defaults = UserDefaults.standard
    private let configured = "p1.watch.coach.bound"
    var needsPairing: Bool { !defaults.bool(forKey: configured) }
    private var retry = false
    private var dayFromServer: String?
    private var attempts = 0
    private var provider: WCSession?
    private let noRedirect = NoRedirect()
    private lazy var client: URLSession = {
        let settings = URLSessionConfiguration.ephemeral
        settings.timeoutIntervalForRequest = 9
        settings.timeoutIntervalForResource = 15
        settings.httpShouldSetCookies = false
        settings.urlCredentialStorage = nil
        settings.urlCache = nil
        return URLSession(configuration: settings, delegate: noRedirect, delegateQueue: nil)
    }()

    init(_ diary: P1WatchDiary) {
        self.diary = diary
        super.init()
        if WCSession.isSupported() {
            provider = WCSession.default
            provider?.delegate = self
            provider?.activate()
        }
        if defaults.bool(forKey: configured) { state = .linked }
    }

    private func key(create: Bool) -> String? {
        guard let bundle = Bundle.main.bundleIdentifier else { return nil }
        let marker = "p1.watch.coach.installation"
        var install = defaults.string(forKey: marker)
        if create && install == nil {
            install = UUID().uuidString
            defaults.set(install, forKey: marker)
        }
        guard let install, !install.isEmpty else { return nil }
        let base: [String:Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: bundle + ".notebook",
            kSecAttrAccount as String: install,
        ]
        var lookup = base
        lookup[kSecReturnData as String] = true
        var item: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        if status == errSecSuccess, let data = item as? Data {
            return String(data: data, encoding: .utf8)
        }
        guard create, status == errSecItemNotFound else { return nil }
        let token = (UUID().uuidString + "-" + UUID().uuidString).lowercased()
        var add = base
        add[kSecValueData as String] = Data(token.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(add as CFDictionary, nil) == errSecSuccess else { return nil }
        return token
    }

    private func request(_ resource: String, key: String, data: Data? = nil) async throws -> (Int,Data) {
        guard let origin = Bundle.main.object(forInfoDictionaryKey: "P1CoachOrigin") as? String,
              var url = URLComponents(string: origin), url.scheme == "https",
              url.host?.isEmpty == false, url.user == nil, url.password == nil, url.fragment == nil,
              url.query == nil, ["", "/"].contains(url.path) else { throw URLError(.badURL) }
        url.path = "/p1/v1/watch/" + resource
        if resource == "plan" { url.queryItems = [.init(name: "date", value: diary.today)] }
        guard let endpoint = url.url else { throw URLError(.badURL) }
        var req = URLRequest(url: endpoint)
        req.httpMethod = resource == "pair" ? "POST" : data == nil ? "GET" : "PUT"
        req.setValue("Bearer " + key, forHTTPHeaderField: "Authorization")
        if let data {
            req.httpBody = data
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let (body, response) = try await client.data(for: req)
        guard let http = response as? HTTPURLResponse, http.url == endpoint,
              body.count <= 262144 else { throw URLError(.badServerResponse) }
        return (http.statusCode, body)
    }

    func refresh(pair: Bool = false) {
        if syncing { retry = true; return }
        if !pair && !defaults.bool(forKey: configured) {
            requestSeed()
            return
        }
        syncing = true
        onChange?()
        Task {
            defer {
                syncing = false
                onChange?()
                if retry { retry = false; refresh() }
            }
            do {
                guard let secret = key(create: pair) else { state = .offline; return }
                if pair {
                    let (status, body) = try await request("pair", key: secret)
                    let result = try? JSONSerialization.jsonObject(with: body) as? [String:Any]
                    if status == 202 {
                        let code = SHA256.hash(data: Data(secret.utf8)).prefix(4).map { String(format: "%02x", $0) }.joined()
                        guard result?["code"] as? String == code else { state = .failed; return }
                        state = .pending(code)
                        return
                    }
                    guard status == 200, result?["status"] as? String == "paired" else { state = .unpaired; return }
                    defaults.set(true, forKey: configured)
                }
                for payload in diary.pending {
                    let (status, receipt) = try await request("workout", key: secret, data: payload)
                    if status == 401 { invalidate(); return }
                    guard status == 200 else { state = .failed; return }
                    if !diary.acknowledge(receipt), diary.pending.contains(payload) {
                        state = .failed
                        return
                    }
                }
                let (status, data) = try await request("plan", key: secret)
                if status == 401 { invalidate(); return }
                guard status == 200 || status == 404 else { state = .failed; return }
                if status == 200 && mayReplacePlan?() == true {
                    let didApply = diary.apply(data)
                    if !didApply && diary.plan == nil && diary.index == 0 { state = .failed; return }
                    if didApply { dayFromServer = diary.today }
                }
                state = .linked
            } catch {
                state = .offline
                requestSeed()
            }
        }
    }

    private func invalidate() {
        defaults.set(false, forKey: configured)
        state = .unpaired
    }

    private func importSeed(_ fields: [String:String]) {
        guard mayReplacePlan?() == true, dayFromServer != diary.today, diary.index == 0 else { return }
        var changed = false
        if let raw = fields["planJSON"] { changed = diary.apply(Data(raw.utf8)) }
        if let raw = fields["completedJSON"] {
            changed = diary.importCompleted(Data(raw.utf8)) || changed
        }
        if changed { onChange?() }
    }

    private func requestSeed() {
        guard let session = provider, session.activationState == .activated,
              dayFromServer != diary.today, diary.index == 0 else { return }
        if let fields = session.receivedApplicationContext as? [String:String] { importSeed(fields) }
        guard session.isReachable, attempts < 3 else { return }
        attempts += 1
        session.sendMessage(["action":"dailyPlan"], replyHandler: { [weak self] values in
            let fields = values as? [String:String] ?? [:]
            Task { @MainActor in self?.importSeed(fields) }
        }, errorHandler: { _ in })
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
                             error: Error?) {
        Task { @MainActor [weak self] in self?.requestSeed() }
    }
    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        Task { @MainActor [weak self] in self?.requestSeed() }
    }
    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String:Any]) {
        let fields = applicationContext as? [String:String] ?? [:]
        Task { @MainActor [weak self] in self?.importSeed(fields) }
    }
}

private final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
