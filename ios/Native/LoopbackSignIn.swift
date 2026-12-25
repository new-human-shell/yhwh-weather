import UIKit
import Network
import SafariServices
import CryptoKit
import Security

struct PlanFailure: LocalizedError {
    let errorDescription: String?
    init(_ description: String) { errorDescription = description }
}

extension Data {
    var planBase64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
    init?(planBase64URL value: String) {
        var s = value.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        s += String(repeating: "=", count: (4 - s.count % 4) % 4)
        self.init(base64Encoded: s)
    }
}

// Keep the host in the foreground under a system Safari sheet. Only the ephemeral
// IPv4 loopback endpoint is bound, including while waiting for browser consent.
@MainActor final class LoopbackSignIn: NSObject, SFSafariViewControllerDelegate {
    private var listener: NWListener?
    private var sheet: SFSafariViewController?
    private var continuation: CheckedContinuation<[String: String], Error>?
    private var timeout: Task<Void, Never>?
    private var sockets: [UUID: NWConnection] = [:]
    private(set) var redirect = ""
    let state: String, nonce: String, verifier: String
    var challenge: String { Data(SHA256.hash(data: Data(verifier.utf8))).planBase64URL }

    override init() {
        func random() -> String { SymmetricKey(size: .bits256).withUnsafeBytes { Data($0).planBase64URL } }
        state = random(); nonce = random(); verifier = random()
        super.init()
    }

    func authorize(presenter: UIViewController, query: [String: String]) async throws -> [String: String] {
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        let server = try NWListener(using: parameters)
        listener = server
        return try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            server.stateUpdateHandler = { [weak self, weak presenter] status in
                Task { @MainActor in
                    guard let self = self, self.continuation != nil else { return }
                    switch status {
                    case .ready:
                        guard let port = server.port, let presenter = presenter, presenter.viewIfLoaded?.window != nil else {
                            self.cancel(); return
                        }
                        self.redirect = "http://127.0.0.1:\(port.rawValue)/auth/callback"
                        var fields = query
                        fields["redirect_uri"] = self.redirect
                        fields["state"] = self.state; fields["nonce"] = self.nonce
                        fields["code_challenge_method"] = "S256"; fields["code_challenge"] = self.challenge
                        var parts = URLComponents(string: "https://auth.openai.com/api/accounts/authorize")!
                        parts.queryItems = fields.map { URLQueryItem(name: $0.key, value: $0.value) }
                        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
                        guard let url = parts.url else { self.cancel(); return }
                        let browser = SFSafariViewController(url: url)
                        browser.delegate = self; self.sheet = browser
                        presenter.present(browser, animated: true)
                    case .failed: self.finish(.failure(PlanFailure("Could not start the local sign-in callback.")))
                    default: break
                    }
                }
            }
            server.newConnectionHandler = { [weak self] socket in
                Task { @MainActor in
                    guard let self = self, self.sockets.count < 8 else { socket.cancel(); return }
                    let key = UUID()
                    self.sockets[key] = socket
                    socket.start(queue: .main)
                    self.read(socket, id: key, header: Data())
                }
            }
            server.start(queue: .main)
            timeout = Task {
                try? await Task.sleep(nanoseconds: 600_000_000_000)
                if !Task.isCancelled { self.finish(.failure(PlanFailure("Sign-in timed out. Try again."))) }
            }
        }
    }

    private func read(_ socket: NWConnection, id: UUID, header: Data) {
        socket.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] part, _, done, error in
            Task { @MainActor in
                guard let self = self else { socket.cancel(); return }
                var data = header
                if let part = part { data.append(part) }
                guard error == nil, data.count <= 16384 else {
                    self.sockets.removeValue(forKey: id); socket.cancel(); return
                }
                if let text = String(data: data, encoding: .utf8), let end = text.range(of: "\r\n\r\n") {
                    let lines = text[..<end.lowerBound].components(separatedBy: "\r\n")
                    let first = (lines.first ?? "").components(separatedBy: " ")
                    let host = "127.0.0.1:\(self.listener?.port?.rawValue ?? 0)"
                    var callback: [String: String]?
                    if first.count == 3, first[0] == "GET", first[2].hasPrefix("HTTP/1."),
                       lines.dropFirst().filter({ $0.lowercased().hasPrefix("host:") }).map({ $0.dropFirst(5).trimmingCharacters(in: .whitespaces) }) == [host],
                       first[1].hasPrefix("/auth/callback?"),
                       let parts = URLComponents(string: first[1]), parts.path == "/auth/callback" {
                        var values: [String: String] = [:]
                        var valid = true
                        for item in parts.queryItems ?? [] {
                            guard values[item.name] == nil, let v = item.value else { valid = false; break }
                            values[item.name] = v
                        }
                        if valid, values["state"] == self.state,
                           values["iss"] == nil || values["iss"] == "https://auth.openai.com" { callback = values }
                    }
                    let page = callback == nil ? "Unrecognized return." : "You can return to the app."
                    let response = "HTTP/1.1 " + (callback == nil ? "400 Bad Request" : "200 OK") + "\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: \(page.utf8.count)\r\n\r\n" + page
                    socket.send(content: Data(response.utf8), completion: .contentProcessed { _ in
                        Task { @MainActor in
                            self.sockets.removeValue(forKey: id); socket.cancel()
                            if let callback = callback { self.finish(.success(callback)) }
                        }
                    })
                } else if done {
                    self.sockets.removeValue(forKey: id); socket.cancel()
                } else { self.read(socket, id: id, header: data) }
            }
        }
    }

    func safariViewControllerDidFinish(_ controller: SFSafariViewController) { cancel() }
    func cancel() { finish(.failure(CancellationError())) }
    private func finish(_ result: Result<[String: String], Error>) {
        guard let completion = continuation else { return }
        continuation = nil
        listener?.cancel(); listener = nil
        for socket in sockets.values { socket.cancel() }
        sockets.removeAll(); timeout?.cancel(); timeout = nil
        sheet?.dismiss(animated: true); sheet = nil
        completion.resume(with: result)
    }
}

// Apple's Security framework verifies the RS256 signature. The DER wrapper
// converts the two public JWK integers to the PKCS#1 input SecKey accepts.
enum PlanIdentity {
    static func validate(token: String, keys: [[String: Any]], client: String, nonce: String?, subject: String?) throws -> [String: Any] {
        let invalid = PlanFailure("Could not verify this ChatGPT identity.")
        let parts = token.components(separatedBy: ".")
        guard parts.count == 3, let rawHeader = Data(planBase64URL: parts[0]),
              let header = try JSONSerialization.jsonObject(with: rawHeader) as? [String: Any],
              header["alg"] as? String == "RS256", let kid = header["kid"] as? String,
              let key = keys.first(where: { $0["kid"] as? String == kid && $0["kty"] as? String == "RSA" &&
                  ($0["alg"] == nil || $0["alg"] as? String == "RS256") &&
                  ($0["use"] == nil || $0["use"] as? String == "sig") }),
              let n = key["n"] as? String, let e = key["e"] as? String,
              let modulus = Data(planBase64URL: n), let exponent = Data(planBase64URL: e),
              !modulus.isEmpty, !exponent.isEmpty, let signature = Data(planBase64URL: parts[2]) else { throw invalid }
        func der(_ tag: UInt8, _ bytes: Data) -> Data {
            var length = bytes.count
            var prefix = Data([tag])
            if length < 128 { prefix.append(UInt8(length)) } else {
                var size: [UInt8] = []
                while length > 0 { size.insert(UInt8(length & 255), at: 0); length >>= 8 }
                prefix.append(0x80 | UInt8(size.count)); prefix.append(contentsOf: size)
            }
            return prefix + bytes
        }
        func integer(_ data: Data) -> Data {
            der(2, data[data.startIndex] >= 128 ? Data([0]) + data : data)
        }
        let bytes = der(48, integer(modulus) + integer(exponent))
        let attrs: [CFString: Any] = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic]
        guard let publicKey = SecKeyCreateWithData(bytes as CFData, attrs as CFDictionary, nil),
              SecKeyVerifySignature(publicKey, .rsaSignatureMessagePKCS1v15SHA256,
                 Data((parts[0] + "." + parts[1]).utf8) as CFData, signature as CFData, nil),
              let payload = Data(planBase64URL: parts[1]),
              let claims = try JSONSerialization.jsonObject(with: payload) as? [String: Any] else { throw invalid }
        let now = Date().timeIntervalSince1970
        let audience = claims["aud"] as? [String] ?? (claims["aud"] as? String).map { [$0] } ?? []
        guard audience.contains(client), claims["iss"] as? String == "https://auth.openai.com",
              let expiry = claims["exp"] as? Double, expiry > now,
              let issued = claims["iat"] as? Double, issued <= now + 90,
              (claims["nbf"] as? Double ?? 0) <= now + 60,
              let sub = claims["sub"] as? String, !sub.isEmpty, subject == nil || sub == subject,
              nonce == nil || claims["nonce"] as? String == nonce,
              (audience.count == 1 && claims["azp"] == nil) || claims["azp"] as? String == client else { throw invalid }
        return claims
    }
}
