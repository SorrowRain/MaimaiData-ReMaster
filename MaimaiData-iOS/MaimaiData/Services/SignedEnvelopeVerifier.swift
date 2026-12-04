import CryptoKit
import Foundation

struct SignedEnvelopeHeader: Decodable {
    let schemaVersion: Int
    let configVersion: Int64
    let minAppVersion: String?
    let issuedAt: String?
    let audience: String
}

struct VerifiedEnvelope {
    let keyId: String
    let header: SignedEnvelopeHeader
    let rawSignedData: Data
}

enum SignedEnvelopeVerifier {
    private static let maxEnvelopeBytes = 256 * 1024

    // Stream the body so an oversized response cannot be buffered before verification.
    static func readHTTPResponse(_ request: URLRequest, using session: URLSession) async throws -> (Data, HTTPURLResponse) {
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard http.statusCode == 200 else {
            bytes.task.cancel()
            return (Data(), http)
        }
        guard http.expectedContentLength <= Int64(maxEnvelopeBytes) else {
            bytes.task.cancel()
            throw URLError(.dataLengthExceedsMaximum)
        }
        var data = Data()
        for try await byte in bytes {
            guard data.count < maxEnvelopeBytes else {
                bytes.task.cancel()
                throw URLError(.dataLengthExceedsMaximum)
            }
            data.append(byte)
        }
        return (data, http)
    }

    private struct SignedEnvelope: Decodable {
        let keyId: String
        let signed: String
        let signature: String
    }

    static func verify(
        _ data: Data,
        publicKeysById: [String: String],
        expectedAudience: String
    ) -> VerifiedEnvelope? {
        let decoder = JSONDecoder()
        guard data.count <= maxEnvelopeBytes, let envelope = try? decoder.decode(SignedEnvelope.self, from: data),
              !envelope.keyId.isEmpty,
              let encodedKey = publicKeysById[envelope.keyId],
              let keyData = decodeBase64(encodedKey),
              let key = try? P256.Signing.PublicKey(derRepresentation: keyData),
              let signedData = decodeBase64(envelope.signed),
              let signatureData = decodeBase64(envelope.signature),
              let signature = try? P256.Signing.ECDSASignature(derRepresentation: signatureData),
              key.isValidSignature(signature, for: Data("remaidata-v1\n".utf8) + signedData),
              !signedData.contains(0), String(data: signedData, encoding: .utf8) != nil,
              let header = try? decoder.decode(SignedEnvelopeHeader.self, from: signedData),
              header.audience.utf8.elementsEqual(expectedAudience.utf8),
              header.schemaVersion >= 1, header.configVersion > 0 else { return nil }
        return VerifiedEnvelope(keyId: envelope.keyId, header: header, rawSignedData: signedData)
    }

    private static func decodeBase64(_ value: String) -> Data? {
        guard let bytes = Data(base64Encoded: value), !bytes.isEmpty,
              bytes.base64EncodedString() == value else { return nil }
        return bytes
    }
}
