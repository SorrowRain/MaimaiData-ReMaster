import CryptoKit
import Foundation
import Security

/// 玩家身份档案与分渠道凭据统一保存在 Keychain；UserDefaults 仅保存当前激活身份 UUID 与界面偏好。
enum AccountCredentialStore {
    // Changing the Keychain service would hide credentials created by earlier versions.
    private static let service = "dev.0xsr.maimaidata.accounts"
    private static let identitiesV3Key = "player_identities_v3"
    private static let profilesV2Key = "score_profiles_v2"
    private static let legacyAccountsKey = "saved_accounts"
    private static let selfHostedEndpointKey = "self_hosted_endpoint_v1"

    struct LoadedIdentities {
        let identities: [PlayerIdentity]
        let activeIdentityId: String?
        let loadFailed: Bool
    }

    enum Read<Value> {
        case found(Value)
        case notFound
        case failed

        func value() throws -> Value? {
            switch self {
            case .found(let value): return value
            case .notFound: return nil
            case .failed: throw StorageError.read
            }
        }
    }

    enum StorageError: LocalizedError {
        case read, write, rollback, accountMismatch

        var errorDescription: String? {
            switch self {
            case .read: return "无法读取本地凭据，已暂停写入，请解锁设备后重试"
            case .write: return "无法保存本地凭据，请检查可用空间后重试"
            case .rollback: return "还原原有凭据失败，已暂停写入，请核对档案"
            case .accountMismatch: return "凭据与当前绑定的账号不匹配，请重新绑定"
            }
        }
    }

    @discardableResult
    private static func delete(_ key: String) -> Bool {
        let status = SecItemDelete(baseQuery(key) as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }

    // MARK: - Self-Hosted Endpoint Configuration

    static func deleteSelfHostedEndpointConfig() {
        delete(selfHostedEndpointKey)
    }

    // MARK: - Split Per-Channel Secrets

    private static func slot(_ channel: SyncChannelKind, _ id: String) -> String {
        switch channel {
        case .selfHosted: return selfHostedSecretKey(for: id)
        case .lxns: return lxnsSecretKey(for: id)
        case .divingFish: return divingFishSecretKey(for: id)
        }
    }

    static func decodeSecret<T: ChannelSecret>(_ type: T.Type, from raw: Read<Data>) -> Read<T> {
        switch raw {
        case .found(let data):
            guard let value = try? JSONDecoder().decode(T.self, from: data) else { return .failed }
            return .found(value)
        case .notFound: return .notFound
        case .failed: return .failed
        }
    }

    static func loadSecret<T: ChannelSecret>(_ type: T.Type, for id: String) -> Read<T> {
        decodeSecret(type, from: loadDataResult(slot(T.channel, id)))
    }

    /// On foreground recovery, do not release a read-failure latch just because
    /// metadata is available again. A missing slot may still be rebound normally.
    static func boundSecretsReadable(_ identities: [PlayerIdentity]) -> Bool {
        for identity in identities {
            if identity.selfHosted != nil, case .failed = loadSecret(SelfHostedSecret.self, for: identity.id) { return false }
            if identity.lxns != nil, case .failed = loadSecret(LXNSSecret.self, for: identity.id) { return false }
            if identity.divingFish != nil, case .failed = loadSecret(DivingFishSecret.self, for: identity.id) { return false }
        }
        return true
    }

    static func checkedSecret<T: ChannelSecret>(_ read: Read<T>, accountKey: String) throws -> T? {
        guard var secret = try read.value() else { return nil }
        // A nil key is an old installation. Bind the key in memory and upgrade on the next save.
        guard secret.accountKey == nil || secret.accountKey == accountKey else { throw StorageError.accountMismatch }
        secret.accountKey = accountKey
        return secret
    }

    @discardableResult
    static func saveSecret<T: ChannelSecret>(_ secret: T, for id: String) -> Bool {
        guard let data = try? JSONEncoder().encode(secret) else { return false }
        return saveData(data, key: slot(T.channel, id))
    }

    @discardableResult
    static func deleteSecret(_ channel: SyncChannelKind, for id: String) -> Bool {
        delete(slot(channel, id))
    }

    @discardableResult
    static func deleteAllChannelSecrets(for identityId: String) -> Bool {
        SyncChannelKind.allCases.map { deleteSecret($0, for: identityId) }.allSatisfy { $0 }
    }

    private static func channelSecret(_ id: String, _ channel: SyncChannelKind) throws -> (any ChannelSecret)? {
        switch channel {
        case .selfHosted: return try loadSecret(SelfHostedSecret.self, for: id).value()
        case .lxns: return try loadSecret(LXNSSecret.self, for: id).value()
        case .divingFish: return try loadSecret(DivingFishSecret.self, for: id).value()
        }
    }

    private static func ownerKey(_ secret: any ChannelSecret) -> String? {
        if let key = secret.accountKey { return key }
        // Older password slots predate accountKey but still carry the username.
        guard let df = secret as? DivingFishSecret, df.importToken.isEmpty, !df.username.isEmpty else { return nil }
        return df.username
    }

    static func checkUnbind(_ identity: PlayerIdentity, channel: SyncChannelKind) throws {
        guard let bound = identity.bindingKey(for: channel), !bound.isEmpty else { throw StorageError.accountMismatch }
        if let secret = try channelSecret(identity.id, channel), let key = ownerKey(secret), key != bound {
            throw StorageError.accountMismatch
        }
    }

    /// The committed unbind retains its previous account proof. Never sweep absent
    /// bindings in general: a newly written slot may precede its binding metadata.
    static func recoverUnbindings(_ snapshot: LoadedIdentities,
                                  read: (String, SyncChannelKind) throws -> (any ChannelSecret)?,
                                  remove: (String, SyncChannelKind) -> Bool) throws {
        guard !snapshot.loadFailed else { throw StorageError.read }
        var pendingError: Error?
        for identity in snapshot.identities {
            for channel in SyncChannelKind.allCases where identity.bindingKey(for: channel) == nil {
                let link = identity.archiveLink(for: channel)
                guard link.version > 0, UUID(uuidString: link.id) != nil, let proof = link.accountProof,
                      proof.range(of: #"^[0-9a-f]{64}\z"#, options: .regularExpression) != nil else { continue }
                do {
                    guard let secret = try read(identity.id, channel) else { continue }
                    if let key = ownerKey(secret), "\(identity.id)|\(channel.rawValue)|\(key)".sha256Hex != proof { continue }
                    guard remove(identity.id, channel) else { throw StorageError.write }
                } catch { pendingError = error }
            }
        }
        if let pendingError { throw pendingError }
    }

    // Retain the exact prior payload (including fields unknown to this build) for rollback.
    static func replaceSlot(previous: Read<Data>, replacement: Data, write: (Data?) -> Bool,
                            saveMetadata: () -> Bool) throws {
        let old = try previous.value()
        guard write(replacement) else { throw StorageError.write }
        guard saveMetadata() else {
            guard write(old) else { throw StorageError.rollback }
            throw StorageError.write
        }
    }

    static func commitBinding<T: ChannelSecret>(_ secret: T, for id: String, identities: [PlayerIdentity]) throws {
        guard let key = identities.first(where: { $0.id == id })?.bindingKey(for: T.channel) else {
            throw StorageError.accountMismatch
        }
        var tagged = secret
        tagged.accountKey = key
        let name = slot(T.channel, id)
        let previous = loadDataResult(name)
        _ = try decodeSecret(T.self, from: previous).value()
        try replaceSlot(previous: previous, replacement: JSONEncoder().encode(tagged), write: { data in
            if let data { return saveData(data, key: name) }
            return delete(name)
        }, saveMetadata: { saveIdentities(identities) })
    }

    // MARK: - Player Identities v3 (+ Mechanical v2 / Legacy Upgrade)

    @discardableResult
    static func saveIdentities(_ identities: [PlayerIdentity]) -> Bool {
        guard let data = try? JSONEncoder().encode(identities) else { return false }
        return saveData(data, key: identitiesV3Key)
    }

    static func resetIdentitiesAfterLoadFailure(defaults: UserDefaults = .standard) -> Bool {
        // This service is private to the account store. Enumerating decoded identities would miss orphan slots.
        let query = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service] as [String: Any]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { return false }
        [PreferenceKeys.activeIdentityId, PreferenceKeys.activeProfileId, PreferenceKeys.savedAccounts,
         PreferenceKeys.username, PreferenceKeys.password, PreferenceKeys.cookie, PreferenceKeys.dfNickname]
            .forEach { defaults.removeObject(forKey: $0) }
        return true
    }

    private struct IdentityRow: Decodable {
        let value: PlayerIdentity?
        init(from decoder: Decoder) { value = try? PlayerIdentity(from: decoder) }
    }

    static func identitySnapshot(from data: Data, activeID: String?) -> LoadedIdentities {
        guard let rows = try? JSONDecoder().decode([IdentityRow].self, from: data) else {
            return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
        }
        var seen = Set<String>()
        let valid = rows.compactMap(\.value).filter {
            UUID(uuidString: $0.id) != nil && seen.insert($0.id).inserted
        }
        let active = valid.contains { $0.id == activeID } ? activeID : valid.first?.id
        return LoadedIdentities(identities: valid, activeIdentityId: active, loadFailed: valid.count != rows.count)
    }

    static func decodeIdentitiesLossy(from data: Data) -> [PlayerIdentity]? {
        let snapshot = identitySnapshot(from: data, activeID: nil)
        return snapshot.loadFailed && snapshot.identities.isEmpty ? nil : snapshot.identities
    }

    static func decodeLegacyProfiles(_ data: Data) -> [ScoreProfile]? {
        guard String(data: data, encoding: .utf8) != nil,
              let profiles = try? JSONDecoder().decode([ScoreProfile].self, from: data),
              Set(profiles.map(\.id)).count == profiles.count else { return nil }
        return profiles
    }

    struct LegacyV1 {
        let accounts: [SavedAccount]
        let username, password, cookie: String

        /// A v3 list alone is not proof of a successful import. Every old login
        /// must have one matching binding and a readable copy of its credentials.
        func canRetire(_ snapshot: LoadedIdentities, read: (String) throws -> DivingFishSecret?) throws -> Bool {
            guard !snapshot.loadFailed, !accounts.contains(where: { $0.username.isEmpty }),
                  !username.isEmpty || (password.isEmpty && cookie.isEmpty) else { return false }
            var names = Set(accounts.map(\.username))
            if !username.isEmpty { names.insert(username) }
            for name in names {
                let owners = snapshot.identities.filter { $0.divingFish?.username == name }
                guard owners.count == 1, let binding = owners[0].divingFish, binding.accountKey == name,
                      binding.authMethod == .divingFishPassword, let stored = try read(owners[0].id),
                      stored.username == name, stored.accountKey == nil || stored.accountKey == name else { return false }
                // Migration takes the first entry. A later, different password
                // or a separate current login must not be discarded as a duplicate.
                if accounts.contains(where: { $0.username == name && !$0.password.isEmpty && $0.password != stored.password }) {
                    return false
                }
                if name == username {
                    if !password.isEmpty && stored.password != password { return false }
                    if !cookie.isEmpty && stored.cookie != cookie { return false }
                }
            }
            return !names.isEmpty
        }
    }

    private static func legacyV1(_ defaults: UserDefaults) throws -> LegacyV1 {
        func legacyString(_ key: String) throws -> String {
            guard let bytes = try loadDataResult(key).value() else { return defaults.string(forKey: key) ?? "" }
            guard let string = String(data: bytes, encoding: .utf8) else { throw StorageError.read }
            return string
        }
        let data = try loadDataResult(legacyAccountsKey).value() ?? defaults.data(forKey: PreferenceKeys.savedAccounts)
        let accounts = try data.map { try JSONDecoder().decode([SavedAccount].self, from: $0) } ?? []
        return try LegacyV1(accounts: accounts, username: defaults.string(forKey: PreferenceKeys.username) ?? "",
                            password: legacyString(PreferenceKeys.password), cookie: legacyString(PreferenceKeys.cookie))
    }

    private static func retireLegacyV1(_ old: LegacyV1, snapshot: LoadedIdentities, defaults: UserDefaults) -> LoadedIdentities {
        // A Keychain value may have shadowed an older defaults copy. Verify both before deleting either.
        var accounts = old.accounts
        if let data = defaults.object(forKey: PreferenceKeys.savedAccounts) {
            guard let data = data as? Data, let rows = try? JSONDecoder().decode([SavedAccount].self, from: data) else { return snapshot }
            if rows != accounts { accounts += rows }
        }
        for (key, value) in [(PreferenceKeys.password, old.password), (PreferenceKeys.cookie, old.cookie)] {
            if let raw = defaults.object(forKey: key) {
                guard let copy = raw as? String, copy.isEmpty || copy == value else { return snapshot }
            }
        }
        let all = LegacyV1(accounts: accounts, username: old.username, password: old.password, cookie: old.cookie)
        do {
            guard try all.canRetire(snapshot, read: { try loadSecret(DivingFishSecret.self, for: $0).value() }) else { return snapshot }
        } catch {
            // A currently bound v3 slot itself could not be read. Keep its write guard.
            return LoadedIdentities(identities: snapshot.identities, activeIdentityId: snapshot.activeIdentityId, loadFailed: true)
        }
        // Keep the username until all credential-bearing keys have been removed.
        guard delete(PreferenceKeys.password), delete(PreferenceKeys.cookie), delete(legacyAccountsKey) else {
            SyncDiagnostics.shared.record(operation: "credentials", message: "旧凭据清理未完成，下次加载时重试")
            return snapshot
        }
        [PreferenceKeys.password, PreferenceKeys.cookie, PreferenceKeys.savedAccounts,
         PreferenceKeys.dfNickname, PreferenceKeys.username].forEach { defaults.removeObject(forKey: $0) }
        return snapshot
    }

    static func loadOrMigrateIdentities(
        defaults: UserDefaults = .standard,
        appSupportDir: URL
    ) -> LoadedIdentities {
        let storedActiveId = defaults.string(forKey: PreferenceKeys.activeIdentityId)?.lowercased()

        switch loadDataResult(identitiesV3Key) {
        case .found(let existingData):
            let snapshot = identitySnapshot(from: existingData, activeID: storedActiveId)
            guard !snapshot.loadFailed else { return snapshot }
            if let old = try? legacyV1(defaults) {
                let verified = retireLegacyV1(old, snapshot: snapshot, defaults: defaults)
                if verified.loadFailed { return verified }
            }
            do {
                try recoverUnbindings(snapshot, read: channelSecret) { id, channel in deleteSecret(channel, for: id) }
            } catch {
                SyncDiagnostics.shared.record(operation: "credentials", message: "已解绑渠道凭据清理未完成，下次加载时重试")
            }
            if snapshot.activeIdentityId != storedActiveId {
                defaults.set(snapshot.activeIdentityId, forKey: PreferenceKeys.activeIdentityId)
            }
            return snapshot
        case .failed:
            // Keychain unavailable (e.g. device locked) — engage write-guard latch.
            return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
        case .notFound:
            break
        }

        // Check mechanical 1:1 upgrade from v2 `score_profiles_v2`
        switch loadDataResult(profilesV2Key) {
        case .found(let v2Data):
            guard let v2Profiles = decodeLegacyProfiles(v2Data) else {
                return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
            }
            let v2ActiveId = defaults.string(forKey: PreferenceKeys.activeProfileId)?.lowercased()
            var secretsById: [UUID: ScoreProfileSecret] = [:]
            for p in v2Profiles {
                switch loadLegacyV2SecretResult(for: p.id) {
                case .found(let secret):
                    secretsById[p.id] = secret
                case .notFound:
                    secretsById[p.id] = ScoreProfileSecret()
                case .failed:
                    // Secret existed in Keychain but could not be read/decoded — abort upgrade instead of losing credentials.
                    return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
                }
            }
            let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
            let upgraded = ScoreSyncEngine.upgradeLegacyProfiles(
                v2Profiles,
                secretsById: secretsById,
                nowEpochMs: nowMs
            )

            for entry in upgraded {
                let id = entry.identity.id
                if var lxns = entry.lxns {
                    lxns.accountKey = entry.identity.lxns?.accountKey
                    guard saveSecret(lxns, for: id) else {
                        return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
                    }
                }
                if var df = entry.df {
                    df.accountKey = entry.identity.divingFish?.accountKey
                    guard saveSecret(df, for: id) else {
                        return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
                    }
                }
            }

            let identities = upgraded.map(\.identity)
            guard saveIdentities(identities) else {
                return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
            }
            let validActiveId = identities.contains(where: { $0.id == v2ActiveId })
                ? v2ActiveId
                : identities.first?.id
            defaults.set(validActiveId, forKey: PreferenceKeys.activeIdentityId)

            // Scores remain untouched until the per-identity SQLite cutover succeeds.
            delete(profilesV2Key)
            defaults.removeObject(forKey: PreferenceKeys.activeProfileId)
            for p in v2Profiles {
                delete(legacyProfileSecretKey(for: p.id))
            }

            return LoadedIdentities(
                identities: identities,
                activeIdentityId: validActiveId,
                loadFailed: false
            )
        case .failed:
            return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
        case .notFound:
            break
        }

        // One-time migration from v1 single-provider Diving-Fish UserDefaults/Keychain
        guard let old = try? legacyV1(defaults) else {
            return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
        }
        let migrated = buildMigratedProfiles(
            legacyAccounts: old.accounts,
            currentUsername: old.username,
            currentPassword: old.password,
            currentCookie: old.cookie,
            currentNickname: defaults.string(forKey: PreferenceKeys.dfNickname) ?? ""
        )
        var secretsById: [UUID: ScoreProfileSecret] = [:]
        for item in migrated.entries {
            secretsById[item.profile.id] = item.secret
        }
        let nowMs = Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
        let upgraded = ScoreSyncEngine.upgradeLegacyProfiles(
            migrated.entries.map(\.profile),
            secretsById: secretsById,
            nowEpochMs: nowMs
        )

        for entry in upgraded {
            let id = entry.identity.id
            if var df = entry.df {
                df.accountKey = entry.identity.divingFish?.accountKey
                guard saveSecret(df, for: id) else {
                    return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
                }
            }
            if let uname = entry.identity.divingFish?.username, !uname.isEmpty {
                do { try ArchiveMigration(directory: appSupportDir).linkLegacyAccount(uname, to: id) }
                catch { return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true) }
            }
        }

        let identities = upgraded.map(\.identity)
        if !saveIdentities(identities) {
            return LoadedIdentities(identities: [], activeIdentityId: nil, loadFailed: true)
        }
        let activeId = migrated.activeProfileId?.uuidString.lowercased()
        defaults.set(activeId, forKey: PreferenceKeys.activeIdentityId)

        let snapshot = LoadedIdentities(identities: identities, activeIdentityId: activeId, loadFailed: false)
        return retireLegacyV1(old, snapshot: snapshot, defaults: defaults)
    }

    @discardableResult
    static func deleteLegacyProfileSecret(for identityId: String) -> Bool {
        delete("profile_secret_\(identityId.lowercased())")
    }

    private static func legacyProfileSecretKey(for profileId: UUID) -> String {
        "profile_secret_\(profileId.uuidString.lowercased())"
    }

    private enum SecretLoadResult {
        case found(ScoreProfileSecret)
        case notFound
        case failed
    }

    private static func loadLegacyV2SecretResult(for profileId: UUID) -> SecretLoadResult {
        let key = legacyProfileSecretKey(for: profileId)
        switch loadDataResult(key) {
        case .notFound:
            return .notFound
        case .failed:
            return .failed
        case .found(let data):
            guard let decoded = try? JSONDecoder().decode(ScoreProfileSecret.self, from: data) else {
                return .failed
            }
            return .found(decoded)
        }
    }

    /// Pure migration builder exposed for unit testing (legacy v1 -> v2 compatibility).
    static func buildMigratedProfiles(
        legacyAccounts: [SavedAccount],
        currentUsername: String,
        currentPassword: String,
        currentCookie: String,
        currentNickname: String
    ) -> (entries: [(profile: ScoreProfile, secret: ScoreProfileSecret)], activeProfileId: UUID?) {
        var entries: [(profile: ScoreProfile, secret: ScoreProfileSecret)] = []
        var activeId: UUID?

        for acct in legacyAccounts where !acct.username.isEmpty {
            if entries.contains(where: { $0.profile.accountKey == acct.username }) { continue }
            let isCurrent = (acct.username == currentUsername)
            let id = UUID()
            let profile = ScoreProfile(
                id: id,
                provider: .divingFish,
                authMethod: .divingFishPassword,
                accountKey: acct.username,
                username: acct.username,
                nickname: isCurrent ? currentNickname : "",
                lastSyncedAt: nil
            )
            let secret = ScoreProfileSecret(
                password: acct.password.isEmpty && isCurrent ? currentPassword : acct.password,
                cookie: isCurrent ? currentCookie : ""
            )
            entries.append((profile, secret))
            if isCurrent {
                activeId = id
            }
        }

        if !currentUsername.isEmpty, activeId == nil {
            let id = UUID()
            let profile = ScoreProfile(
                id: id,
                provider: .divingFish,
                authMethod: .divingFishPassword,
                accountKey: currentUsername,
                username: currentUsername,
                nickname: currentNickname,
                lastSyncedAt: nil
            )
            let secret = ScoreProfileSecret(password: currentPassword, cookie: currentCookie)
            entries.insert((profile, secret), at: 0)
            activeId = id
        }

        return (entries, activeId)
    }

    // MARK: - Keychain Helpers

    private static func selfHostedSecretKey(for identityId: String) -> String {
        "identity_sh_\(identityId.lowercased())"
    }

    private static func lxnsSecretKey(for identityId: String) -> String {
        "identity_lxns_\(identityId.lowercased())"
    }

    private static func divingFishSecretKey(for identityId: String) -> String {
        "identity_df_\(identityId.lowercased())"
    }

    private static func loadDataResult(_ key: String) -> Read<Data> {
        var query = baseQuery(key)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecSuccess, let data = result as? Data {
            return .found(data)
        }
        if status == errSecItemNotFound {
            return .notFound
        }
        return .failed
    }

    @discardableResult
    private static func saveData(_ data: Data, key: String) -> Bool {
        let query = baseQuery(key)
        let attributes = [kSecValueData as String: data]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecSuccess {
            return true
        }
        if status == errSecItemNotFound {
            var item = query
            item.merge(attributes) { _, new in new }
            return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
        }
        return false
    }

    private static func baseQuery(_ key: String) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
    }
}

extension String {
    /// 用于脱敏标识（如 Token 指纹或旧版缓存文件名），不用于密码哈希。
    var sha256Hex: String {
        SHA256.hash(data: Data(utf8)).map { String(format: "%02x", $0) }.joined()
    }
}
