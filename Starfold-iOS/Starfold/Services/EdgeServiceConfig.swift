import Foundation

struct EdgeServiceConfig {
    let baseURL: String
    let publicKeysById: [String: String]

    var isConfigured: Bool {
        guard let url = URLComponents(string: baseURL), let host = url.host, !host.isEmpty,
              url.user == nil, url.password == nil, url.query == nil, url.fragment == nil else { return false }
        return !publicKeysById.isEmpty && (url.scheme == "https" ||
            (url.scheme == "http" && ["localhost", "127.0.0.1"].contains(host.lowercased())))
    }

    static func builtIn(infoDictionary: [String: Any]? = Bundle.main.infoDictionary) -> Self {
        resolve(baseURL: infoDictionary?["EdgeServiceBaseURL"] as? String ?? "",
                publicKeyK1: infoDictionary?["EdgePublicKeyK1"] as? String ?? "",
                publicKeyK2: infoDictionary?["EdgePublicKeyK2"] as? String ?? "")
    }

    static func resolve(baseURL: String, publicKeyK1: String, publicKeyK2: String) -> Self {
        func clean(_ value: String) -> String {
            let value = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return value.hasPrefix("$(") ? "" : value
        }
        let keys = ["k1": clean(publicKeyK1), "k2": clean(publicKeyK2)].filter { !$0.value.isEmpty }
        return Self(baseURL: clean(baseURL), publicKeysById: keys)
    }
}
