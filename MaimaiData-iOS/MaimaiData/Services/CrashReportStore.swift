import Foundation
import MetricKit

final class CrashReportStore: NSObject, MXMetricManagerSubscriber {
    static let shared = CrashReportStore()

    private let lock = NSLock()
    private var summaryURL: URL?

    private override init() {}

    func configure(directoryURL: URL) {
        let url = directoryURL.appendingPathComponent("last_crash_summary.txt")
        lock.lock()
        summaryURL = url
        lock.unlock()
        guard ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil else { return }
        MXMetricManager.shared.add(self)
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        guard let payload = payloads.filter({ !($0.crashDiagnostics ?? []).isEmpty }).max(by: { $0.timeStampEnd < $1.timeStampEnd }),
              let diagnostic = payload.crashDiagnostics?.last else { return }
        let timestamp = payload.timeStampEnd.ISO8601Format()
        let appVersion = diagnostic.applicationVersion
        let osVersion = diagnostic.metaData.osVersion
        let signal = diagnostic.signal?.stringValue ?? ""
        let exceptionType = diagnostic.exceptionType?.stringValue ?? ""
        let terminationReason = diagnostic.terminationReason ?? ""
        let stack = String(data: diagnostic.callStackTree.jsonRepresentation(), encoding: .utf8) ?? ""
        let summary = Self.formatSummary(timestamp: timestamp, appVersion: appVersion, osVersion: osVersion,
                                         signal: signal, exceptionType: exceptionType,
                                         terminationReason: terminationReason, callStack: stack)
        write(summary)
    }

    func loadSummary() -> String {
        lock.lock()
        defer { lock.unlock() }
        let url = summaryURL
        guard let url, let data = try? Data(contentsOf: url) else { return "" }
        return Self.capSummary(FeedbackService.sanitizeDiagnosticsForUpload(String(data: data, encoding: .utf8) ?? ""))
    }

    func clear() {
        lock.lock()
        defer { lock.unlock() }
        let url = summaryURL
        if let url { try? FileManager.default.removeItem(at: url) }
    }

    static func formatSummary(timestamp: String, appVersion: String, osVersion: String,
                              signal: String, exceptionType: String, terminationReason: String,
                              callStack: String) -> String {
        var lines = ["timestamp=\(SyncDiagnostics.shared.sanitize(timestamp, limit: 64))", "appVersion=\(SyncDiagnostics.shared.sanitize(appVersion, limit: 64))",
                     "osVersion=\(SyncDiagnostics.shared.sanitize(osVersion, limit: 64))"]
        if !signal.isEmpty { lines.append("signal=\(SyncDiagnostics.shared.sanitize(signal, limit: 64))") }
        if !exceptionType.isEmpty { lines.append("exceptionType=\(SyncDiagnostics.shared.sanitize(exceptionType, limit: 128))") }
        if !terminationReason.isEmpty { lines.append("terminationReason=\(SyncDiagnostics.shared.sanitize(terminationReason, limit: 256))") }
        if !callStack.isEmpty { lines.append("callStack=\(SyncDiagnostics.shared.sanitize(callStack, limit: 4000))") }
        return capSummary(lines.joined(separator: "\n"))
    }

    private static func capSummary(_ text: String) -> String {
        guard text.utf8.count > 16 * 1024 else { return text }
        var bytes = Data(text.utf8.prefix(16 * 1024))
        while String(data: bytes, encoding: .utf8) == nil { bytes.removeLast() }
        return String(decoding: bytes, as: UTF8.self)
    }

    private func write(_ summary: String) {
        lock.lock()
        defer { lock.unlock() }
        let url = summaryURL
        guard let url, let data = summary.data(using: .utf8) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: .atomic)
    }
}
