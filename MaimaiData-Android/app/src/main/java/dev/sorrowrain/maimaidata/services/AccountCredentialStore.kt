package dev.sorrowrain.maimaidata.services

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.sorrowrain.maimaidata.models.ChannelSecret
import dev.sorrowrain.maimaidata.models.SyncChannelKind
import dev.sorrowrain.maimaidata.models.archiveLink
import dev.sorrowrain.maimaidata.models.bindingKey
import dev.sorrowrain.maimaidata.models.DivingFishSecret
import dev.sorrowrain.maimaidata.models.LXNSSecret
import dev.sorrowrain.maimaidata.models.PlayerIdentity
import dev.sorrowrain.maimaidata.models.SavedAccount
import dev.sorrowrain.maimaidata.models.ScoreAuthMethod
import dev.sorrowrain.maimaidata.models.ScoreProfile
import dev.sorrowrain.maimaidata.models.ScoreProfileSecret
import dev.sorrowrain.maimaidata.models.ScoreProvider
import dev.sorrowrain.maimaidata.models.SelfHostedSecret
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed `AndroidKeyStore` AES-256-GCM encrypted credential store for v3
 * [PlayerIdentity] and split per-channel secret slots under `context.filesDir/credentials/`.
 * Matches iOS `AccountCredentialStore.swift` 1:1.
 */
object AccountCredentialStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "maimaidata_master_key_v1"
    private const val CREDENTIALS_DIR_NAME = "credentials"
    private const val IDENTITIES_V3_SLOT = "player_identities_v3"
    private const val PROFILES_V2_SLOT = "score_profiles_v2"
    private const val SELF_HOSTED_ENDPOINT_SLOT = "self_hosted_endpoint_v1"
    private const val PENDING_OAUTH_SLOT = "pending_lxns_oauth_v1"
    private const val GCM_TAG_BITS = 128

    @Serializable
    data class PersistedPKCESession(
        val codeVerifier: String,
        val state: String,
        val targetIdentityId: String? = null,
        val createdAtEpochMs: Long,
        val bindingRevision: String? = null
    ) {
        fun matches(identities: List<PlayerIdentity>, now: Long): Boolean =
            createdAtEpochMs in (now - 15L * 60_000)..now && bindingRevision != null &&
                bindingRevision == oauthRevision(identities, targetIdentityId)
    }

    // A restored callback must refer to the original binding, even across process death.
    // A login without a target can resolve to any existing profile.
    internal fun oauthRevision(identities: List<PlayerIdentity>, target: String?): String? {
        val relevant = if (target == null) identities.sortedBy { it.id }
            else listOf(identities.singleOrNull { it.id == target } ?: return null)
        return relevant.joinToString("|") { player ->
            player.id + player.archiveLinks.toSortedMap().entries.joinToString { (channel, link) ->
                "$channel:${link.id}:${link.version}"
            }
        }.sha256Hex()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    data class LoadedIdentities(
        val identities: List<PlayerIdentity>,
        val activeIdentityId: String?,
        val loadFailed: Boolean
    )

    data class MigratedProfileEntry(
        val profile: ScoreProfile,
        val secret: ScoreProfileSecret
    )

    data class MigrationResult(
        val entries: List<MigratedProfileEntry>,
        val activeProfileId: String?
    )

    // Self-Hosted Endpoint Cleanup

    @Synchronized
    fun deleteSelfHostedEndpointConfig(context: Context) {
        deleteSlot(context, SELF_HOSTED_ENDPOINT_SLOT)
    }

    // Split Per-Channel Secrets

    sealed interface Read<out T> {
        data class Found<T>(val value: T) : Read<T>
        data object NotFound : Read<Nothing>
        data object Failed : Read<Nothing>

        fun valueOrNull(): T? = when (this) {
            is Found -> value
            NotFound -> null
            Failed -> throw StorageError.ReadFailed()
        }
    }

    sealed class StorageError(message: String) : Exception(message) {
        class ReadFailed : StorageError("无法读取本地凭据，已暂停写入，请解锁设备后重试")
        class WriteFailed : StorageError("无法保存本地凭据，请检查可用空间后重试")
        class RollbackFailed : StorageError("还原原有凭据失败，已暂停写入，请核对档案")
        class AccountMismatch : StorageError("凭据与当前绑定的账号不匹配，请重新绑定")
    }

    private fun slot(channel: SyncChannelKind, id: String): String = when (channel) {
        SyncChannelKind.SELF_HOSTED -> selfHostedSecretSlot(id)
        SyncChannelKind.LXNS -> lxnsSecretSlot(id)
        SyncChannelKind.DIVING_FISH -> divingFishSecretSlot(id)
    }

    internal fun channel(secret: ChannelSecret): SyncChannelKind = when (secret) {
        is SelfHostedSecret -> SyncChannelKind.SELF_HOSTED
        is LXNSSecret -> SyncChannelKind.LXNS
        is DivingFishSecret -> SyncChannelKind.DIVING_FISH
    }

    private fun encodeSecret(secret: ChannelSecret, accountKey: String? = secret.accountKey): ByteArray = when (secret) {
        is SelfHostedSecret -> json.encodeToString(secret.copy(accountKey = accountKey))
        is LXNSSecret -> json.encodeToString(secret.copy(accountKey = accountKey))
        is DivingFishSecret -> json.encodeToString(secret.copy(accountKey = accountKey))
    }.encodeToByteArray()

    internal fun decodeSecret(channel: SyncChannelKind, raw: Read<ByteArray>): Read<ChannelSecret> = when (raw) {
        Read.NotFound -> Read.NotFound
        Read.Failed -> Read.Failed
        is Read.Found -> runCatching {
            val text = raw.value.decodeToString(throwOnInvalidSequence = true)
            val secret = when (channel) {
                SyncChannelKind.SELF_HOSTED -> json.decodeFromString<SelfHostedSecret>(text)
                SyncChannelKind.LXNS -> json.decodeFromString<LXNSSecret>(text)
                SyncChannelKind.DIVING_FISH -> json.decodeFromString<DivingFishSecret>(text)
            }
            Read.Found(secret)
        }.getOrElse { Read.Failed }
    }

    @Synchronized
    fun loadSecret(context: Context, id: String, channel: SyncChannelKind): Read<ChannelSecret> =
        decodeSecret(channel, readEncryptedResult(context, slot(channel, id)))

    // Check bound slots as well as metadata before releasing a read-failure latch.
    fun boundSecretsReadable(context: Context, identities: List<PlayerIdentity>): Boolean =
        identities.all { identity ->
            SyncChannelKind.entries.all { channel ->
                identity.bindingKey(channel) == null || loadSecret(context, identity.id, channel) != Read.Failed
            }
        }

    internal fun checkedSecret(read: Read<ChannelSecret>, accountKey: String): ChannelSecret? {
        val secret = read.valueOrNull() ?: return null
        if (secret.accountKey != null && secret.accountKey != accountKey) throw StorageError.AccountMismatch()
        return when (secret) {
            is SelfHostedSecret -> secret.copy(accountKey = accountKey)
            is LXNSSecret -> secret.copy(accountKey = accountKey)
            is DivingFishSecret -> secret.copy(accountKey = accountKey)
        }
    }

    @Synchronized
    fun saveSecret(context: Context, id: String, secret: ChannelSecret): Boolean =
        writeEncryptedBytes(context, slot(channel(secret), id), encodeSecret(secret))

    @Synchronized
    fun deleteSecret(context: Context, id: String, channel: SyncChannelKind): Boolean =
        deleteSlot(context, slot(channel, id))

    @Synchronized
    fun deleteAllChannelSecrets(context: Context, identityId: String): Boolean =
        SyncChannelKind.entries.map { deleteSecret(context, identityId, it) }.all { it }

    private fun ownerKey(secret: ChannelSecret): String? {
        // Older password slots predate accountKey but still carry the username.
        return secret.accountKey ?: (secret as? DivingFishSecret)?.takeIf {
            it.importToken.isEmpty() && it.username.isNotEmpty()
        }?.username
    }

    fun checkUnbind(context: Context, identity: PlayerIdentity, channel: SyncChannelKind) {
        val bound = identity.bindingKey(channel)
        if (bound.isNullOrEmpty()) throw StorageError.AccountMismatch()
        val key = loadSecret(context, identity.id, channel).valueOrNull()?.let(::ownerKey)
        if (key != null && key != bound) throw StorageError.AccountMismatch()
    }

    /** The committed unbind retains its previous account proof. Never sweep absent
     * bindings in general: a newly written slot may precede its binding metadata. */
    internal fun recoverUnbindings(
        snapshot: LoadedIdentities, read: (String, SyncChannelKind) -> ChannelSecret?,
        remove: (String, SyncChannelKind) -> Boolean
    ) {
        if (snapshot.loadFailed) throw StorageError.ReadFailed()
        var pendingError: StorageError? = null
        for (identity in snapshot.identities) {
            for (channel in SyncChannelKind.entries) {
                if (identity.bindingKey(channel) != null) continue
                val link = identity.archiveLink(channel)
                if (link.version <= 0 || link.accountProof?.matches(Regex("[0-9a-f]{64}")) != true ||
                    runCatching { UUID.fromString(link.id).toString() }.getOrNull() != link.id.lowercase(Locale.ROOT)) continue
                try {
                    val secret = read(identity.id, channel) ?: continue
                    val key = ownerKey(secret)
                    val source = json.encodeToString(channel).trim('"')
                    if (key != null && "${identity.id}|$source|$key".sha256Hex() != link.accountProof) continue
                    if (!remove(identity.id, channel)) throw StorageError.WriteFailed()
                } catch (error: StorageError) {
                    pendingError = error
                }
            }
        }
        pendingError?.let { throw it }
    }

    internal fun replaceSlot(
        previous: Read<ByteArray>, replacement: ByteArray, write: (ByteArray?) -> Boolean, saveMetadata: () -> Boolean
    ) {
        val old = previous.valueOrNull()
        if (!write(replacement)) throw StorageError.WriteFailed()
        if (!runCatching { saveMetadata() }.getOrDefault(false)) {
            if (!write(old)) throw StorageError.RollbackFailed()
            throw StorageError.WriteFailed()
        }
    }

    @Synchronized
    fun commitBinding(context: Context, id: String, secret: ChannelSecret, identities: List<PlayerIdentity>) {
        val channel = channel(secret)
        val accountKey = identities.firstOrNull { it.id == id }?.bindingKey(channel) ?: throw StorageError.AccountMismatch()
        val name = slot(channel, id)
        val previous = readEncryptedResult(context, name)
        decodeSecret(channel, previous).valueOrNull()
        replaceSlot(previous, encodeSecret(secret, accountKey), write = { data ->
            if (data != null) writeEncryptedBytes(context, name, data) else deleteSlot(context, name)
        }, saveMetadata = { saveIdentities(context, identities) })
    }

    // Player Identities v3 (+ Mechanical v2 / Legacy Upgrade)

    // Pending LXNS OAuth PKCE Session

    @Synchronized
    fun savePendingOAuthSession(context: Context, session: PersistedPKCESession): Boolean {
        val bytes = json.encodeToString(session).toByteArray(Charsets.UTF_8)
        return writeEncryptedBytes(context, PENDING_OAUTH_SLOT, bytes)
    }

    @Synchronized
    fun loadPendingOAuthSession(context: Context): PersistedPKCESession? {
        val raw = readEncryptedBytes(context, PENDING_OAUTH_SLOT) ?: return null
        return runCatching {
            json.decodeFromString<PersistedPKCESession>(raw.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    @Synchronized
    fun clearPendingOAuthSession(context: Context) {
        deleteSlot(context, PENDING_OAUTH_SLOT)
    }

    @Synchronized
    fun resetIdentitiesAfterLoadFailure(context: Context, prefs: SharedPreferences): Boolean = runCatching {
        // The directory is exclusive to this store, including legacy, pending and orphaned slots.
        val dir = credentialsDir(context)
        val files = dir.listFiles() ?: return false
        if (!files.sortedBy { it.name.startsWith(IDENTITIES_V3_SLOT) }.all { it.delete() }) return false
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (store.containsAlias(MASTER_KEY_ALIAS)) store.deleteEntry(MASTER_KEY_ALIAS)
        prefs.edit().remove(PreferenceKeys.activeIdentityId).remove(PreferenceKeys.activeProfileId)
            .remove(PreferenceKeys.savedAccounts).remove(PreferenceKeys.username).remove(PreferenceKeys.password)
            .remove(PreferenceKeys.cookie).remove(PreferenceKeys.dfNickname).commit()
    }.getOrDefault(false)

    internal fun identitySnapshot(rawText: String, activeId: String?): LoadedIdentities {
        val array = runCatching { json.parseToJsonElement(rawText) }.getOrNull() as? JsonArray
            ?: return LoadedIdentities(emptyList(), null, true)
        val recovered = ArrayList<PlayerIdentity>(array.size)
        val seen = mutableSetOf<String>()
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val id = obj["id"] as? JsonPrimitive ?: continue
            if (!id.isString || runCatching { UUID.fromString(id.content).toString() }.getOrNull() != id.content.lowercase(Locale.ROOT)) continue
            val direct = runCatching { json.decodeFromJsonElement<PlayerIdentity>(obj) }.getOrNull()
            val decoded = direct ?: runCatching {
                json.decodeFromJsonElement<PlayerIdentity>(JsonObject(obj.filterKeys { it != "lastSyncMode" }))
            }.getOrNull() ?: continue
            val lower = decoded.id.lowercase(Locale.ROOT)
            if (seen.add(lower)) recovered += decoded.copy(id = lower)
        }
        val active = activeId?.takeIf { it in seen } ?: recovered.firstOrNull()?.id
        return LoadedIdentities(recovered, active, recovered.size != array.size)
    }

    internal fun decodeIdentitiesLossy(rawText: String): List<PlayerIdentity>? {
        val snapshot = identitySnapshot(rawText, null)
        return snapshot.identities.takeUnless { snapshot.loadFailed && it.isEmpty() }
    }

    @Synchronized
    fun saveIdentities(context: Context, identities: List<PlayerIdentity>): Boolean {
        val bytes = json.encodeToString(identities).toByteArray(Charsets.UTF_8)
        return writeEncryptedBytes(context, IDENTITIES_V3_SLOT, bytes)
    }

    internal fun decodeLegacyProfiles(data: ByteArray): List<ScoreProfile>? = runCatching {
        val seen = hashSetOf<String>()
        json.decodeFromString<List<ScoreProfile>>(data.decodeToString(throwOnInvalidSequence = true)).map { profile ->
            val id = profile.id.lowercase(Locale.ROOT)
            require(UUID.fromString(id).toString() == id && seen.add(id))
            profile.copy(id = id)
        }
    }.getOrNull()

    internal class LegacyV1(
        val accounts: List<SavedAccount>, val username: String, val password: String, val cookie: String
    ) {
        /** A v3 list alone is not proof of a successful import. Every old login
         * must have one matching binding and a readable copy of its credentials. */
        fun canRetire(snapshot: LoadedIdentities, read: (String) -> DivingFishSecret?): Boolean {
            if (snapshot.loadFailed || accounts.any { it.username.isEmpty() } ||
                (username.isEmpty() && (password.isNotEmpty() || cookie.isNotEmpty()))) return false
            val names = accounts.mapTo(mutableSetOf()) { it.username }
            if (username.isNotEmpty()) names.add(username)
            for (name in names) {
                val owner = snapshot.identities.singleOrNull { it.divingFish?.username == name } ?: return false
                val binding = owner.divingFish ?: return false
                if (binding.accountKey != name || binding.authMethod != ScoreAuthMethod.DIVING_FISH_PASSWORD) return false
                val stored = read(owner.id) ?: return false
                if (stored.username != name || (stored.accountKey != null && stored.accountKey != name)) return false
                // Migration takes the first entry. A later, different password
                // or a separate current login must not be discarded as a duplicate.
                if (accounts.any { it.username == name && it.password.isNotEmpty() && it.password != stored.password }) {
                    return false
                }
                if (name == username) {
                    if (password.isNotEmpty() && stored.password != password) return false
                    if (cookie.isNotEmpty() && stored.cookie != cookie) return false
                }
            }
            return names.isNotEmpty()
        }
    }

    private fun legacyV1(prefs: SharedPreferences): LegacyV1 {
        val raw = prefs.getString(PreferenceKeys.savedAccounts, null)
        val accounts = if (raw.isNullOrEmpty()) emptyList() else json.decodeFromString<List<SavedAccount>>(raw)
        return LegacyV1(accounts, prefs.getString(PreferenceKeys.username, null).orEmpty(),
            prefs.getString(PreferenceKeys.password, null).orEmpty(), prefs.getString(PreferenceKeys.cookie, null).orEmpty())
    }

    private fun retireLegacyV1(context: Context, prefs: SharedPreferences, old: LegacyV1, snapshot: LoadedIdentities): LoadedIdentities {
        val verified = try {
            old.canRetire(snapshot) { id ->
                loadSecret(context, id, SyncChannelKind.DIVING_FISH).valueOrNull() as? DivingFishSecret
            }
        } catch (_: StorageError.ReadFailed) {
            // A currently bound v3 slot itself could not be read. Keep its write guard.
            return snapshot.copy(loadFailed = true)
        }
        if (!verified) return snapshot
        val cleared = runCatching {
            prefs.edit().remove(PreferenceKeys.savedAccounts).remove(PreferenceKeys.username)
                .remove(PreferenceKeys.password).remove(PreferenceKeys.cookie).remove(PreferenceKeys.dfNickname).commit()
        }.getOrDefault(false)
        if (!cleared) SyncDiagnostics.record(operation = "credentials", message = "旧凭据清理未完成，下次加载时重试")
        return snapshot
    }

    @Synchronized
    fun loadOrMigrateIdentities(
        context: Context,
        prefs: SharedPreferences
    ): LoadedIdentities {
        val storedActiveId = prefs.getString(PreferenceKeys.activeIdentityId, null)
            ?.takeIf { it.isNotEmpty() }
            ?.lowercase(Locale.ROOT)

        // Check v3 identities first
        when (val v3Read = readEncryptedResult(context, IDENTITIES_V3_SLOT)) {
            is Read.Found -> {
                val snapshot = runCatching {
                    identitySnapshot(v3Read.value.decodeToString(throwOnInvalidSequence = true), storedActiveId)
                }.getOrElse { LoadedIdentities(emptyList(), null, true) }
                if (snapshot.loadFailed) return snapshot
                runCatching { legacyV1(prefs) }.getOrNull()?.let {
                    val verified = retireLegacyV1(context, prefs, it, snapshot)
                    if (verified.loadFailed) return verified
                }
                try {
                    recoverUnbindings(snapshot, { id, channel -> loadSecret(context, id, channel).valueOrNull() },
                        { id, channel -> deleteSecret(context, id, channel) })
                } catch (_: StorageError) {
                    SyncDiagnostics.record(operation = "credentials", message = "已解绑渠道凭据清理未完成，下次加载时重试")
                }
                if (snapshot.activeIdentityId != storedActiveId) {
                    prefs.edit().putString(PreferenceKeys.activeIdentityId, snapshot.activeIdentityId).apply()
                }
                return snapshot
            }
            is Read.Failed -> {
                return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
            }
            is Read.NotFound -> Unit
        }

        // Mechanical 1:1 upgrade from v2 `score_profiles_v2`
        when (val v2Read = readEncryptedResult(context, PROFILES_V2_SLOT)) {
            is Read.Found -> {
                val v2Profiles = decodeLegacyProfiles(v2Read.value)
                    ?: return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)

                val v2ActiveId = prefs.getString(PreferenceKeys.activeProfileId, null)
                    ?.takeIf { it.isNotEmpty() }
                    ?.lowercase(Locale.ROOT)
                val secretsById = HashMap<String, ScoreProfileSecret>(v2Profiles.size)
                for (profile in v2Profiles) {
                    when (val secRes = loadLegacyV2SecretResult(context, profile.id)) {
                        is SecretLoadResult.Found -> secretsById[profile.id] = secRes.secret
                        is SecretLoadResult.NotFound -> secretsById[profile.id] = ScoreProfileSecret()
                        is SecretLoadResult.Failed -> {
                            return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
                        }
                    }
                }
                val upgraded = ScoreSyncEngine.upgradeLegacyProfiles(
                    legacyProfiles = v2Profiles,
                    secretsById = secretsById,
                    nowEpochMs = System.currentTimeMillis()
                )

                // Scores stay untouched until the per-identity SQLite cutover succeeds.
                for (entry in upgraded) {
                    val id = entry.identity.id
                    entry.lxns?.let { lxns ->
                        if (!saveSecret(context, id, lxns.copy(accountKey = entry.identity.lxns?.accountKey))) {
                            return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
                        }
                    }
                    entry.divingFish?.let { df ->
                        if (!saveSecret(context, id, df.copy(accountKey = entry.identity.divingFish?.accountKey))) {
                            return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
                        }
                    }
                }

                val identities = upgraded.map { it.identity }
                if (!saveIdentities(context, identities)) {
                    return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
                }
                val validActiveId = if (identities.any { it.id == v2ActiveId }) {
                    v2ActiveId
                } else {
                    identities.firstOrNull()?.id
                }
                prefs.edit()
                    .putString(PreferenceKeys.activeIdentityId, validActiveId)
                    .remove(PreferenceKeys.activeProfileId)
                    .apply()

                deleteSlot(context, PROFILES_V2_SLOT)
                for (profile in v2Profiles) {
                    deleteLegacyProfileSecret(context, profile.id)
                }

                return LoadedIdentities(
                    identities = identities,
                    activeIdentityId = validActiveId,
                    loadFailed = false
                )
            }
            is Read.Failed -> {
                return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
            }
            is Read.NotFound -> Unit
        }

        // One-time migration from legacy v1 preferences
        val old = runCatching { legacyV1(prefs) }.getOrElse { return LoadedIdentities(emptyList(), null, true) }
        val migrated = buildMigratedProfiles(
            legacyAccounts = old.accounts,
            currentUsername = old.username,
            currentPassword = old.password,
            currentCookie = old.cookie,
            currentNickname = prefs.getString(PreferenceKeys.dfNickname, null).orEmpty()
        )
        val secretsById = HashMap<String, ScoreProfileSecret>(migrated.entries.size)
        for (item in migrated.entries) {
            secretsById[item.profile.id] = item.secret
        }
        val upgraded = ScoreSyncEngine.upgradeLegacyProfiles(
            legacyProfiles = migrated.entries.map { it.profile },
            secretsById = secretsById,
            nowEpochMs = System.currentTimeMillis()
        )

        for (entry in upgraded) {
            val id = entry.identity.id
            entry.divingFish?.let { df ->
                if (!saveSecret(context, id, df.copy(accountKey = entry.identity.divingFish?.accountKey))) {
                    return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
                }
            }
            val uname = entry.identity.divingFish?.username.orEmpty()
            if (uname.isNotEmpty()) {
                runCatching { ArchiveMigration(context).linkLegacyAccount(uname, id) }
                    .onFailure { return LoadedIdentities(emptyList(), null, true) }
            }
        }

        val identities = upgraded.map { it.identity }
        if (!saveIdentities(context, identities)) {
            return LoadedIdentities(identities = emptyList(), activeIdentityId = null, loadFailed = true)
        }
        val activeId = migrated.activeProfileId?.lowercase(Locale.ROOT)
        if (activeId != storedActiveId) prefs.edit().putString(PreferenceKeys.activeIdentityId, activeId).apply()
        val snapshot = LoadedIdentities(identities, activeId, false)
        return retireLegacyV1(context, prefs, old, snapshot)
    }

    fun deleteLegacyProfileSecret(context: Context, profileId: String): Boolean =
        deleteSlot(context, "profile_secret_${profileId.lowercase(Locale.ROOT)}")

    private sealed class SecretLoadResult {
        data class Found(val secret: ScoreProfileSecret) : SecretLoadResult()
        data object NotFound : SecretLoadResult()
        data object Failed : SecretLoadResult()
    }

    private fun loadLegacyV2SecretResult(context: Context, profileId: String): SecretLoadResult {
        val slot = "profile_secret_${profileId.lowercase(Locale.ROOT)}"
        return when (val read = readEncryptedResult(context, slot)) {
            is Read.NotFound -> SecretLoadResult.NotFound
            is Read.Failed -> SecretLoadResult.Failed
            is Read.Found -> {
                val decoded = runCatching {
                    json.decodeFromString<ScoreProfileSecret>(read.value.toString(Charsets.UTF_8))
                }.getOrNull() ?: return SecretLoadResult.Failed
                SecretLoadResult.Found(decoded)
            }
        }
    }

    /**
     * Pure JVM-testable migration builder retained for v1 -> v2 test compatibility.
     */
    fun buildMigratedProfiles(
        legacyAccounts: List<SavedAccount>,
        currentUsername: String,
        currentPassword: String,
        currentCookie: String,
        currentNickname: String
    ): MigrationResult {
        val entries = mutableListOf<MigratedProfileEntry>()
        var activeId: String? = null

        for (acct in legacyAccounts) {
            if (acct.username.isEmpty()) continue
            if (entries.any { it.profile.accountKey == acct.username }) continue
            val isCurrent = acct.username == currentUsername
            val id = UUID.randomUUID().toString().lowercase(Locale.ROOT)
            val profile = ScoreProfile(
                id = id,
                provider = ScoreProvider.DIVING_FISH,
                authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD,
                accountKey = acct.username,
                username = acct.username,
                nickname = if (isCurrent) currentNickname else "",
                lastSyncedAtEpochMs = null
            )
            val secret = ScoreProfileSecret(
                password = if (acct.password.isEmpty() && isCurrent) currentPassword else acct.password,
                cookie = if (isCurrent) currentCookie else ""
            )
            entries += MigratedProfileEntry(profile = profile, secret = secret)
            if (isCurrent) {
                activeId = id
            }
        }

        if (currentUsername.isNotEmpty() && activeId == null) {
            val id = UUID.randomUUID().toString().lowercase(Locale.ROOT)
            val profile = ScoreProfile(
                id = id,
                provider = ScoreProvider.DIVING_FISH,
                authMethod = ScoreAuthMethod.DIVING_FISH_PASSWORD,
                accountKey = currentUsername,
                username = currentUsername,
                nickname = currentNickname,
                lastSyncedAtEpochMs = null
            )
            val secret = ScoreProfileSecret(
                password = currentPassword,
                cookie = currentCookie
            )
            entries.add(0, MigratedProfileEntry(profile = profile, secret = secret))
            activeId = id
        }

        return MigrationResult(entries = entries, activeProfileId = activeId)
    }

    // AndroidKeyStore AES-256-GCM Helpers

    private fun selfHostedSecretSlot(identityId: String): String =
        "identity_sh_${identityId.lowercase(Locale.ROOT)}"

    private fun lxnsSecretSlot(identityId: String): String =
        "identity_lxns_${identityId.lowercase(Locale.ROOT)}"

    private fun divingFishSecretSlot(identityId: String): String =
        "identity_df_${identityId.lowercase(Locale.ROOT)}"

    private fun credentialsDir(context: Context): File =
        File(context.filesDir, CREDENTIALS_DIR_NAME).apply { mkdirs() }

    private fun slotFile(context: Context, slot: String): File =
        File(credentialsDir(context), "$slot.enc")

    private fun deleteSlot(context: Context, slot: String): Boolean = runCatching {
        val dest = slotFile(context, slot)
        AtomicFile(dest).delete()
        listOf("", ".new", ".bak", ".tmp").map { suffix ->
            val file = File(dest.path + suffix)
            Files.notExists(file.toPath()) || file.delete()
        }.all { it }
    }.getOrDefault(false)

    private fun writeEncryptedBytes(context: Context, slot: String, plaintext: ByteArray): Boolean = runCatching {
        val encoded = encryptPayload(plaintext, slot, getOrCreateSecretKey())
        val file = AtomicFile(slotFile(context, slot))
        val out = file.startWrite()
        try {
            out.write(encoded)
            out.fd.sync()
            file.finishWrite(out)
        } catch (error: Throwable) {
            file.failWrite(out)
            throw error
        }
        // AtomicFile can log a failed rename without throwing.
        file.readFully().contentEquals(encoded)
    }.getOrDefault(false)

    private fun readEncryptedBytes(context: Context, slot: String): ByteArray? =
        (readEncryptedResult(context, slot) as? Read.Found)?.value

    private fun readEncryptedResult(context: Context, slot: String): Read<ByteArray> = runCatching {
        val file = slotFile(context, slot)
        // openRead also recovers the .bak of older Android AtomicFile implementations.
        if (Files.notExists(file.toPath()) && Files.notExists(File(file.path + ".bak").toPath())) {
            return Read.NotFound
        }
        val bytes = AtomicFile(file).readFully()
        Read.Found(decryptPayload(bytes, slot, getOrCreateSecretKey(create = false)))
    }.getOrElse { Read.Failed }

    // Old byte 0 is just the IV length. The high bit marks new slot-authenticated files,
    // which must never fall back to legacy decryption on an authentication failure.
    private const val AAD_FLAG = 0x80

    internal fun decryptPayload(blob: ByteArray, slot: String, key: SecretKey): ByteArray {
        require(blob.isNotEmpty())
        val header = blob[0].toInt() and 0xff
        val ivLength = header and 0x7f
        require(ivLength in 12..16 && blob.size >= 1 + ivLength + GCM_TAG_BITS / 8)
        val iv = GCMParameterSpec(GCM_TAG_BITS, blob, 1, ivLength)
        fun decrypt(withSlot: Boolean): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, iv)
            if (withSlot) cipher.updateAAD(slot.encodeToByteArray())
            return cipher.doFinal(blob, 1 + ivLength, blob.size - 1 - ivLength)
        }
        return try {
            decrypt(withSlot = true)
        } catch (error: GeneralSecurityException) {
            if (header and AAD_FLAG != 0) throw error
            decrypt(withSlot = false)
        }
    }

    internal fun encryptPayload(plaintext: ByteArray, slot: String, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(slot.encodeToByteArray())
        val iv = cipher.iv
        require(iv.size in 12..16)
        return byteArrayOf((iv.size or AAD_FLAG).toByte()) + iv + cipher.doFinal(plaintext)
    }

    private fun getOrCreateSecretKey(create: Boolean = true): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getEntry(MASTER_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        if (!create || keyStore.containsAlias(MASTER_KEY_ALIAS)) {
            throw IllegalStateException("AndroidKeyStore master key alias exists but could not be loaded")
        }
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}

/** Non-password SHA-256 hex digest for token fingerprinting and legacy cache filename lookup. */
fun String.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        sb.append(String.format(Locale.US, "%02x", b))
    }
    return sb.toString()
}
