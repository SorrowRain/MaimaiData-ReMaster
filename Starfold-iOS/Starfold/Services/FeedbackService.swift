import Foundation

enum FeedbackCategory: String, CaseIterable, Codable, Identifiable {
    case sync, bug, suggestion, other

    var id: String { rawValue }
    var title: String {
        switch self {
        case .sync: "同步异常"
        case .bug: "Bug 反馈"
        case .suggestion: "功能建议"
        case .other: "其他"
        }
    }
}

private let feedbackMessageLimit = 4_000

/// The chart form accepts a comment separately so its prefilled context alone cannot be submitted.
struct FeedbackDraft {
    let category: FeedbackCategory
    let message: String?
    let remaining: Int?
    let contact: String?
    let diagnostics: String?
    let crashSummary: String?

    init(chart: ChartTagIndex.Detail?, category: FeedbackCategory, message: String, contact: String?,
         diagnostics: String?, crashSummary: String?) {
        let comment = message.trimmingCharacters(in: .whitespacesAndNewlines)
        if let chart {
            let prefix = "【谱面标签反馈】\n\(chart.summary)\n\n"
            let body = prefix + comment
            // The transport limits both the original comment and its redacted form.
            let length = body.utf16.count
            let sentLength = length > feedbackMessageLimit ? length : SyncDiagnostics.redactSensitiveTokens(in: body).utf16.count
            let left = feedbackMessageLimit - max(length, sentLength)
            self.category = .suggestion
            self.message = comment.isEmpty || left < 0 ? nil : body
            remaining = left
            self.contact = nil
            self.diagnostics = nil
            self.crashSummary = nil
        } else {
            self.category = category
            self.message = comment.isEmpty ? nil : message
            remaining = nil
            self.contact = contact
            self.diagnostics = diagnostics
            self.crashSummary = crashSummary
        }
    }
}

struct FeedbackRequest: Encodable {
    let category: FeedbackCategory
    let message: String
    let contact: String?
    let platform: String
    let appVersion: String
    let osMajor: String
    let diagnosticsText: String?
    let crashSummary: String?
}

enum FeedbackServiceError: LocalizedError {
    case invalid(String), cooldown, http(Int), network

    var errorDescription: String? {
        switch self {
        case .invalid(let message): message
        case .cooldown: "请稍等片刻后再提交下一条反馈"
        case .http(429): "提交过于频繁，请稍后再试"
        case .http(413): "反馈内容或日志过长，请精简后重试"
        case .http(400): "反馈内容格式有误"
        case .http, .network: "提交失败，请检查网络连接后重试"
        }
    }
}

@MainActor
final class FeedbackService {
    static let shared = FeedbackService()
    private struct Receipt: Decodable { let receiptId: String }
    private let session: URLSession
    private var isSubmitting = false

    private init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 12
        configuration.timeoutIntervalForResource = 12
        session = URLSession(configuration: configuration, delegate: RejectRedirectsDelegate(), delegateQueue: nil)
    }

    nonisolated static func sanitizeDiagnosticsForUpload(_ raw: String) -> String {
        let sanitized = raw.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .components(separatedBy: "\n")
            .map { SyncDiagnostics.shared.sanitize($0, limit: 65536) }
            .joined(separator: "\n")
        // The edge contract measures JavaScript string length in UTF-16 code units.
        let limit = 65_536
        let units = sanitized.utf16
        guard units.count > limit else { return sanitized }
        let cut = units.index(units.endIndex, offsetBy: -limit)
        var start = cut
        if units[units.index(before: cut)] != 10, let newline = units[cut...].firstIndex(of: 10),
           units.index(after: newline) != units.endIndex {
            start = units.index(after: newline)
        }
        if (0xDC00...0xDFFF).contains(units[start]) { start = units.index(after: start) }
        return String(decoding: units[start...], as: UTF16.self)
    }

    nonisolated static func buildAttachmentPreview(diagnostics: String?, crashSummary: String?) -> String {
        var sections: [String] = []
        if let diagnostics, !diagnostics.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            sections.append("【同步日志】\n\(sanitizeDiagnosticsForUpload(diagnostics))")
        }
        if let crashSummary, !crashSummary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            sections.append("【崩溃摘要】\n\(sanitizeDiagnosticsForUpload(crashSummary))")
        }
        return sections.joined(separator: "\n\n")
    }

    nonisolated static func isCooldownActive(lastSubmittedAt: TimeInterval?, now: TimeInterval) -> Bool {
        guard let lastSubmittedAt else { return false }
        let elapsed = now - lastSubmittedAt
        return elapsed >= 0 && elapsed < 60
    }

    nonisolated static func buildRequestBody(category: FeedbackCategory, message: String, contact: String?,
                                             appVersion: String, osMajor: String,
                                             diagnostics: String?, crashSummary: String?) throws -> Data {
        let trimmedMessage = message.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedContact = contact?.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedMessage.isEmpty, trimmedMessage.utf16.count <= feedbackMessageLimit else {
            throw FeedbackServiceError.invalid("反馈内容不能为空且不能超过 4000 字")
        }
        guard (trimmedContact?.utf16.count ?? 0) <= 200 else {
            throw FeedbackServiceError.invalid("联系方式不能超过 200 字")
        }
        // Re-scrub legacy logs, crash details and errors pasted into the
        // message at the send boundary. The explicit contact field is opt-in.
        let safeMessage = SyncDiagnostics.redactSensitiveTokens(in: trimmedMessage)
        guard safeMessage.utf16.count <= feedbackMessageLimit else { throw FeedbackServiceError.http(413) }
        let cleanedDiagnostics = diagnostics.map(sanitizeDiagnosticsForUpload)
        let cleanedCrash = crashSummary.map(sanitizeDiagnosticsForUpload)
        guard (cleanedCrash?.utf16.count ?? 0) <= 32768 else { throw FeedbackServiceError.http(413) }
        let request = FeedbackRequest(category: category, message: safeMessage,
            contact: trimmedContact.flatMap { $0.isEmpty ? nil : $0 }, platform: "ios",
            appVersion: appVersion, osMajor: osMajor,
            diagnosticsText: cleanedDiagnostics.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 },
            crashSummary: cleanedCrash.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 })
        let body = try JSONEncoder().encode(request)
        guard body.count <= 131072 else { throw FeedbackServiceError.http(413) }
        return body
    }

    func submit(category: FeedbackCategory, message: String, contact: String?, diagnostics: String?, crashSummary: String?) async throws -> String {
        let start = DispatchTime.now().uptimeNanoseconds
        let hasLog = diagnostics?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
        let hasCrash = crashSummary?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
        SyncDiagnostics.shared.record(operation: "feedback", message: "开始提交问题反馈（类型：\(category.rawValue)，附带日志：\(hasLog)，附带崩溃：\(hasCrash)）")
        var status: Int?
        do {
            let receipt = try await send(category: category, message: message, contact: contact,
                diagnostics: diagnostics, crashSummary: crashSummary) { status = $0 }
            // Log only a receipt matching the fixed Edge-generated format.
            let safeReceipt = receipt.range(of: #"\AFB-[0-9]{6}-[A-Z2-9]{4}\z"#, options: .regularExpression) == nil ? "unknown" : receipt
            SyncDiagnostics.shared.record(operation: "feedback", statusCode: 201,
                message: "问题反馈提交成功（回执：\(safeReceipt)）", durationMs: SyncDiagnostics.elapsedMs(since: start))
            return receipt
        } catch {
            SyncDiagnostics.shared.record(operation: "feedback", statusCode: status,
                message: "问题反馈提交失败", durationMs: SyncDiagnostics.elapsedMs(since: start))
            throw error
        }
    }

    private func send(category: FeedbackCategory, message: String, contact: String?, diagnostics: String?,
                      crashSummary: String?, onStatus: (Int) -> Void) async throws -> String {
        let defaults = UserDefaults.standard
        let lastSubmittedAt = defaults.object(forKey: PreferenceKeys.feedbackLastSubmittedAt) as? TimeInterval
        guard !isSubmitting, !Self.isCooldownActive(lastSubmittedAt: lastSubmittedAt, now: Date().timeIntervalSince1970) else {
            throw FeedbackServiceError.cooldown
        }
        let body = try Self.buildRequestBody(category: category, message: message, contact: contact,
            appVersion: Bundle.appVersion,
            osMajor: String(ProcessInfo.processInfo.operatingSystemVersion.majorVersion),
            diagnostics: diagnostics, crashSummary: crashSummary)
        let config = EdgeServiceConfig.builtIn()
        guard config.isConfigured,
              let url = URL(string: config.baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/v1/feedback") else {
            throw FeedbackServiceError.network
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = body
        isSubmitting = true
        defer { isSubmitting = false }
        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else { throw FeedbackServiceError.network }
            onStatus(http.statusCode)
            guard http.statusCode == 201 else { throw FeedbackServiceError.http(http.statusCode) }
            let receiptId = try JSONDecoder().decode(Receipt.self, from: data).receiptId
            guard !receiptId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw FeedbackServiceError.network }
            if let crashSummary, !crashSummary.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
               Self.sanitizeDiagnosticsForUpload(CrashReportStore.shared.loadSummary()) == crashSummary {
                CrashReportStore.shared.clear()
            }
            defaults.set(Date().timeIntervalSince1970, forKey: PreferenceKeys.feedbackLastSubmittedAt)
            return receiptId
        } catch let error as FeedbackServiceError {
            throw error
        } catch {
            throw FeedbackServiceError.network
        }
    }
}
