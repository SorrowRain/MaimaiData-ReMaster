package dev.sorrowrain.maimaidata.services

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.ResponseBody
import okio.BufferedSource
import java.io.IOException
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

@Serializable
data class SignedEnvelopeHeader(
    val schemaVersion: Int,
    val configVersion: Long,
    val minAppVersion: String? = null,
    val issuedAt: String? = null,
    val audience: String
)

data class VerifiedEnvelope(
    val keyId: String,
    val header: SignedEnvelopeHeader,
    val rawSignedData: ByteArray
)

object SignedEnvelopeVerifier {
    @Serializable
    private data class SignedEnvelope(val keyId: String, val signed: String, val signature: String)

    private const val MAX_ENVELOPE_BYTES = 256 * 1024

    internal fun readResponseBody(body: ResponseBody): ByteArray {
        if (body.contentLength() > MAX_ENVELOPE_BYTES) throw IOException("Edge envelope too large")
        return readBounded(body.source())
    }

    internal fun readBounded(source: BufferedSource): ByteArray {
        if (source.request(MAX_ENVELOPE_BYTES + 1L)) throw IOException("Edge envelope too large")
        return source.readByteArray()
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun verify(data: ByteArray, publicKeysById: Map<String, String>, expectedAudience: String): VerifiedEnvelope? {
        if (data.size > MAX_ENVELOPE_BYTES) return null
        try {
            val envelope = json.decodeFromString<SignedEnvelope>(data.decodeToString(throwOnInvalidSequence = true))
            if (envelope.keyId.isEmpty()) return null
            val keyData = decodeBase64(publicKeysById[envelope.keyId] ?: return null) ?: return null
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyData)) as? ECPublicKey
                ?: return null
            val p256 = AlgorithmParameters.getInstance("EC").apply {
                init(ECGenParameterSpec("secp256r1"))
            }.getParameterSpec(ECParameterSpec::class.java)
            val params = key.params
            if (params.curve != p256.curve || params.generator != p256.generator ||
                params.order != p256.order || params.cofactor != p256.cofactor) return null

            val signedData = decodeBase64(envelope.signed) ?: return null
            if (0.toByte() in signedData) return null
            val signature = decodeBase64(envelope.signature) ?: return null
            val verifier = Signature.getInstance("SHA256withECDSA").apply {
                initVerify(key)
                update("remaidata-v1\n".encodeToByteArray())
                update(signedData)
            }
            if (!verifier.verify(signature)) return null

            val signedJson = json.parseToJsonElement(signedData.decodeToString(throwOnInvalidSequence = true)).jsonObject
            // The JSON decoder also accepts quoted integers; the wire format requires JSON numbers.
            if ((signedJson["schemaVersion"] as? JsonPrimitive)?.isString != false ||
                (signedJson["configVersion"] as? JsonPrimitive)?.isString != false) return null
            val header = json.decodeFromJsonElement<SignedEnvelopeHeader>(signedJson)
            if (header.audience != expectedAudience || header.schemaVersion < 1 || header.configVersion <= 0) return null
            return VerifiedEnvelope(envelope.keyId, header, signedData)
        } catch (_: Exception) {
            return null
        }
    }

    private fun decodeBase64(value: String): ByteArray? {
        val bytes = Base64.getDecoder().decode(value)
        return bytes.takeIf { it.isNotEmpty() && Base64.getEncoder().encodeToString(it) == value }
    }
}
