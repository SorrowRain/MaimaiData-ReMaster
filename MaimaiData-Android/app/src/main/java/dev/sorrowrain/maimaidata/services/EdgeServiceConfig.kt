package dev.sorrowrain.maimaidata.services

import dev.sorrowrain.maimaidata.BuildConfig
import java.net.URI

data class EdgeServiceConfig(val baseURL: String, val publicKeysById: Map<String, String>) {
    val isConfigured: Boolean
        get() = runCatching {
            val url = URI(baseURL)
            !url.host.isNullOrEmpty() && url.userInfo == null && url.query == null && url.fragment == null &&
                publicKeysById.isNotEmpty() && (url.scheme == "https" ||
                (url.scheme == "http" && url.host.lowercase() in setOf("localhost", "127.0.0.1")))
        }.getOrDefault(false)

    companion object {
        fun builtIn(): EdgeServiceConfig = resolve(BuildConfig.EDGE_SERVICE_BASE_URL,
            BuildConfig.EDGE_PUBLIC_KEY_K1, BuildConfig.EDGE_PUBLIC_KEY_K2)

        fun resolve(baseURL: String, publicKeyK1: String, publicKeyK2: String): EdgeServiceConfig {
            fun clean(value: String) = value.trim().takeUnless { it.startsWith("$(") }.orEmpty()
            return EdgeServiceConfig(clean(baseURL), mapOf("k1" to clean(publicKeyK1),
                "k2" to clean(publicKeyK2)).filterValues { it.isNotEmpty() })
        }
    }
}
