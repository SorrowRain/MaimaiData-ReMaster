import Foundation
import os

final class SyncDiagnostics {
    static let shared = SyncDiagnostics()

    private let queue = DispatchQueue(label: "\(Bundle.appDisplayName).syncDiagnostics")
    private let logger = Logger(subsystem: Bundle.main.bundleIdentifier ?? Bundle.appDisplayName, category: "Sync")
    private var fileURL: URL?
    private var entries: [String] = []

    private let maxEntries = 400
    private let maxFileBytes = 64 * 1024
    private let trimmedFileBytes = 48 * 1024

    private static let formatter: DateFormatter = {
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return df
    }()

    private init() {}

    func configure(directoryURL: URL) {
        let url = directoryURL.appendingPathComponent("sync_diagnostics.log")
        queue.sync {
            self.fileURL = url
            if let data = try? Data(contentsOf: url),
               let text = String(data: data, encoding: .utf8) {
                let loaded = text.split(separator: "\n", omittingEmptySubsequences: true).map(String.init)
                self.entries = Array(loaded.suffix(maxEntries))
            }
        }
    }

    func record(
        operation: String,
        channel: String? = nil,
        statusCode: Int? = nil,
        errorCode: String? = nil,
        message: String,
        uploadedCount: Int? = nil,
        skippedCount: Int? = nil,
        sampleSkippedIds: [Int] = [],
        durationMs: Int? = nil
    ) {
        let timestamp = Self.formatter.string(from: Date())
        var parts = ["[\(timestamp)]", "op=\(sanitize(operation, limit: 40))"]
        if let channel, !channel.isEmpty {
            parts.append("ch=\(sanitize(channel, limit: 30))")
        }
        if let statusCode {
            parts.append("http=\(statusCode)")
        }
        if let errorCode, !errorCode.isEmpty {
            parts.append("err=\(sanitize(errorCode, limit: 60))")
        }
        if let durationMs { parts.append("ms=\(durationMs)") }
        if let uploadedCount {
            parts.append("up=\(uploadedCount)")
        }
        if let skippedCount, skippedCount > 0 {
            parts.append("skip=\(skippedCount)")
        }
        if !sampleSkippedIds.isEmpty {
            let ids = sampleSkippedIds.prefix(5).map(String.init).joined(separator: ",")
            parts.append("skipIds=[\(ids)]")
        }
        let cleanedMessage = sanitize(message, limit: 280)
        if !cleanedMessage.isEmpty {
            parts.append("msg=\"\(cleanedMessage)\"")
        }
        let line = parts.joined(separator: " ")

        logger.log("\(line, privacy: .public)")

        queue.async { [weak self] in
            guard let self else { return }
            self.entries.append(line)
            if self.entries.count > self.maxEntries {
                self.entries.removeFirst(self.entries.count - self.maxEntries)
            }
            self.appendLineToFileLocked(line)
        }
    }

    static func elapsedMs(since start: UInt64) -> Int {
        Int(clamping: (DispatchTime.now().uptimeNanoseconds - start) / 1_000_000)
    }

    // Never pass exception descriptions or arbitrary upstream error codes to the log.
    static func failureFields(_ error: Error) -> (status: Int?, code: String) {
        func http(_ value: Int?) -> Int? { value.flatMap { (100...599).contains($0) ? $0 : nil } }
        if let direct = error as? CNDirectSyncError { return (http(direct.status), direct.category.rawValue) }
        if let api = error as? MaimaiAPIError {
            switch api {
            case .httpError(let status, _): return (http(status), "http")
            case .backendError(let status, let code, _, _):
                return (http(status), backendCodes.contains(code) ? code : "backend")
            case .noPlayerData: return (404, "no_player_data")
            case .invalidPayload: return (nil, "bad_payload")
            case .invalidURL: return (nil, "invalid_url")
            case .missingCookie: return (nil, "missing_cookie")
            case .unauthorized: return (nil, "unauthorized")
            case .oauthStateMismatch: return (nil, "oauth_state_mismatch")
            case .oauthDenied: return (nil, "oauth_denied")
            case .syncInProgress: return (nil, "sync_in_progress")
            case .recordSyncFailedAfterLogin: return (nil, "record_sync_failed_after_login")
            }
        }
        if error is CancellationError { return (nil, "cancelled") }
        if let url = error as? URLError {
            return (nil, url.code == .cancelled ? "cancelled" : "transport")
        }
        if error is DecodingError { return (nil, "bad_payload") }
        return (nil, "unexpected")
    }

    private static let backendCodes: Set<String> = [
        "INVALID_ACCESS_KEY", "INVALID_SYNC_TOKEN", "MISSING_SYNC_TOKEN", "IP_BANNED", "IP_BLOCKED", "USER_NOT_ALLOWED",
        "USER_ID_MISMATCH", "INVALID_QR", "QR_EXPIRED", "AIMEDB_REJECTED", "TITLE_LOGIN_REJECTED", "RATE_LIMITED",
        "SYNC_IN_PROGRESS", "CLIENT_UPGRADE_REQUIRED", "UPSTREAM_CIRCUIT_OPEN", "UPSTREAM_ERROR", "NETWORK_TIMEOUT"
    ]

    func exportText() -> String {
        queue.sync {
            if !entries.isEmpty {
                return Self.redactSensitiveTokens(in: entries.joined(separator: "\n"))
            }
            guard let fileURL,
                  let data = try? Data(contentsOf: fileURL),
                  let text = String(data: data, encoding: .utf8) else {
                return ""
            }
            return Self.redactSensitiveTokens(in: text).trimmingCharacters(in: .whitespacesAndNewlines)
        }
    }

    private func appendLineToFileLocked(_ line: String) {
        guard let fileURL, let payload = (line + "\n").data(using: .utf8) else { return }
        let fm = FileManager.default
        if !fm.fileExists(atPath: fileURL.path) {
            try? payload.write(to: fileURL, options: .atomic)
            return
        }
        if let handle = try? FileHandle(forWritingTo: fileURL) {
            _ = try? handle.seekToEnd()
            try? handle.write(contentsOf: payload)
            try? handle.close()
        }
        guard let attrs = try? fm.attributesOfItem(atPath: fileURL.path),
              let size = attrs[.size] as? Int,
              size > maxFileBytes,
              let data = try? Data(contentsOf: fileURL) else {
            return
        }
        let suffix = data.suffix(trimmedFileBytes)
        if let firstNewline = suffix.firstIndex(of: UInt8(ascii: "\n")) {
            let trimmed = Data(suffix[suffix.index(after: firstNewline)...])
            try? trimmed.write(to: fileURL, options: .atomic)
        } else {
            try? Data(suffix).write(to: fileURL, options: .atomic)
        }
    }

    func sanitize(_ raw: String, limit: Int = 280) -> String {
        let singleLine = Self.redactSensitiveTokens(in: raw)
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "\"", with: "'")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if singleLine.count <= limit { return singleLine }
        return String(singleLine.prefix(limit)) + "…"
    }

    private static let redactionRegexes: [(regex: NSRegularExpression, template: String)] = {
        // Cookies and passwords can contain punctuation and spaces. Treat
        // the rest of that line as private, including every cookie pair.
        let specs: [(String, String)] = [
            (#"(?i)(?<![A-Za-z0-9_-])([A-Za-z0-9_-]*(?:password|passwd|pwd|cookie))['"]?[ \t]*[:=][^\r\n]*"#, "$1=[REDACTED]"),
            (#"(?i)(authorization['"]?[ \t]*[:=][ \t]*['"]?basic[ \t]+)[^\s'"]+"#, "$1[REDACTED]"),
            (#"(?i)(\bbasic[ \t]+)[A-Za-z0-9+/_=-]{8,}"#, "$1[REDACTED]"),
            (#"(?i)Bearer[ \t]+\S+"#, "Bearer [REDACTED]"),
            (#"(?i)(?<![A-Za-z0-9])(?:SGWC)?MAID[A-Za-z0-9+/=_-]+"#, "[REDACTED]"),
            (#"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b"#, "[REDACTED]"),
            (#"(?i)https?://[^\s'"<>]+"#, "[URL_REDACTED]"),
            (#"(?i)((?:(?:failed to connect to|could(?:n't| not) connect to|connect(?:ion)? failed(?: to)?|unknownhostexception:|\bhost)[ \t]+|\bhost[ \t]*[:=][ \t]*)['"]?)(?!\[HOST_REDACTED\])[^\s'"<>,;]+"#, "$1[HOST_REDACTED]"),
            (#"(?i)(?<![A-Za-z0-9_-])([A-Za-z0-9_-]*(?:token|secret|key)|code(?:_verifier)?|user_?id|friend_?code)['"]?[ \t]*[:=][ \t]*['"]?[^\s,;'"&}]+['"]?"#, "$1=[REDACTED]"),
            (#"(?i)[a-z0-9._%+-]{1,64}@[a-z0-9.-]+\.[a-z]{2,}"#, "[REDACTED]"),
            (#"\b[A-Fa-f0-9]{32,}\b"#, "[REDACTED]")
        ]
        return specs.compactMap { pattern, template in
            guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
            return (regex, template)
        }
    }()

    static func redactSensitiveTokens(in text: String) -> String {
        var current = text
        for entry in redactionRegexes {
            let range = NSRange(current.startIndex..., in: current)
            current = entry.regex.stringByReplacingMatches(
                in: current,
                options: [],
                range: range,
                withTemplate: entry.template
            )
        }
        return current
    }
}
