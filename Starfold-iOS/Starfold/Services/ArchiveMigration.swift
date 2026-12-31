import Foundation

/// The only legacy reader. The source files stay byte-for-byte untouched until a checked
/// transaction, atomic rename and independent cutover marker are durable, in that order.
final class ArchiveMigration {
    typealias Failure = RecordRepository.Failure
    let directory: URL
    private let files = FileManager.default
    private var checkedGenerations = Set<String>()
    private var root: URL { directory.appendingPathComponent("ScoreArchives", isDirectory: true) }
    private func path(_ name: String) -> URL { root.appendingPathComponent(name) }

    init(directory: URL) { self.directory = directory }

    private func ensureDirectory() throws {
        var url = root
        try files.createDirectory(at: url, withIntermediateDirectories: true)
        guard try directoryExists(url) else { throw Failure.unreadable }
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
    }

    private func checked(_ id: String) throws -> String {
        guard let uuid = UUID(uuidString: id), uuid.uuidString.lowercased() == id.lowercased() else {
            throw Failure.unreadable
        }
        return id.lowercased()
    }

    private func contents(_ url: URL) throws -> [URL] {
        try files.contentsOfDirectory(at: url, includingPropertiesForKeys: nil)
    }

    private func marker(_ name: String, _ text: String) throws {
        let url = path(name)
        try Data(text.utf8).write(to: url, options: .atomic)
        let file = try FileHandle(forWritingTo: url)
        defer { try? file.close() }
        try file.synchronize()
    }

    // Never follow another owner's file via a symlink or recursively remove a directory.
    private func regularFile(_ url: URL) throws -> URL {
        guard try files.attributesOfItem(atPath: url.path)[.type] as? FileAttributeType == .typeRegular else {
            throw Failure.unreadable
        }
        return url
    }

    private func remove(_ url: URL) throws {
        do { try files.removeItem(at: regularFile(url)) }
        catch CocoaError.fileNoSuchFile, CocoaError.fileReadNoSuchFile { return }
    }

    /// V1 did not have a UUID. Save only the exact filename association before publishing
    /// credentials, so a later rebind cannot adopt another account's old scores.
    func linkLegacyAccount(_ username: String, to identityId: String, requireCopy: Bool = false) throws {
        let owner = try checked(identityId)
        let name = "records_\(username.sha256Hex).json"
        if requireCopy {
            let source = directory.appendingPathComponent(name)
            let copy = directory.appendingPathComponent("records_identity_\(owner).json")
            guard files.fileExists(atPath: source.path), files.fileExists(atPath: copy.path),
                  try files.contentsEqual(atPath: regularFile(source).path, andPath: regularFile(copy).path) else { return }
        }
        guard try contents(directory).contains(where: {
            $0.lastPathComponent == name || $0.lastPathComponent.hasPrefix(name + ".")
        }) else { return }
        try ensureDirectory()
        try marker(owner + ".v1", name)
    }

    private func legacy(_ owner: String) throws -> (scores: [URL], history: [URL]) {
        var bases = ["records_identity_\(owner).json", "records_profile_\(owner).json"]
        let link = path(owner + ".v1")
        if files.fileExists(atPath: link.path) {
            let name = try String(contentsOf: regularFile(link), encoding: .utf8)
            guard name.range(of: #"^records_[a-f0-9]{64}\.json$"#, options: .regularExpression) != nil else {
                throw Failure.unreadable
            }
            bases.append(name)
        }
        let candidates = try contents(directory)
        func matching(_ base: String) -> [URL] {
            candidates.filter {
                $0.lastPathComponent == base || $0.lastPathComponent.hasPrefix(base + ".")
            }.sorted { $0.lastPathComponent < $1.lastPathComponent }
        }
        return (bases.flatMap(matching), Array(matching("history_identity_\(owner).jsonl").reversed()))
    }

    private func archiveNames(_ owner: String) throws -> Set<String> {
        let names = Set(try contents(root).map(\.lastPathComponent))
        guard !names.contains("reset"), !names.contains(owner + ".delete") else { throw Failure.unreadable }
        return names
    }

    /// Only an absent directory is empty. A symlink or an inaccessible path must fail closed.
    private func directoryExists(_ url: URL) throws -> Bool {
        do {
            guard try files.attributesOfItem(atPath: url.path)[.type] as? FileAttributeType == .typeDirectory else {
                throw Failure.unreadable
            }
            return true
        } catch CocoaError.fileNoSuchFile, CocoaError.fileReadNoSuchFile { return false }
    }

    /// Publication, recovery and retirement of old files belong to the normal open path.
    func openPublished(_ identityId: String) throws -> ArchiveDatabase? {
        let owner = try checked(identityId)
        let names: Set<String> = try directoryExists(root) ? archiveNames(owner) : []
        let target = path(owner + ".sqlite")
        guard names.contains(target.lastPathComponent) else {
            guard !names.contains(where: { $0.hasPrefix(owner + ".") }) else { throw Failure.unreadable }
            guard try directoryExists(directory) else { return nil }
            let source = try legacy(owner)
            guard source.scores.isEmpty, source.history.isEmpty else { throw Failure.unreadable }
            return nil
        }
        guard names.contains(owner + ".ready") else { throw Failure.unreadable }
        let db = try ArchiveDatabase(regularFile(target), create: false, readOnly: true)
        _ = try verify(db, owner: owner, published: true, recover: false)
        return db
    }

    func open(_ identityId: String, create: Bool = false, recover: Bool = false) throws -> ArchiveDatabase? {
        let owner = try checked(identityId)
        try ensureDirectory()
        let names = try archiveNames(owner)
        let ready = owner + ".ready"
        let target = path(owner + ".sqlite")
        if !names.contains(target.lastPathComponent) {
            guard !names.contains(ready) else { throw Failure.unreadable }
            let source = try legacy(owner)
            guard create || !source.scores.isEmpty || !source.history.isEmpty else { return nil }
            let staging = path(owner + ".import")
            for suffix in ["", "-journal", "-wal", "-shm"] { try remove(path(staging.lastPathComponent + suffix)) }
            try migrate(owner: owner, db: ArchiveDatabase(staging, create: true),
                        scores: source.scores, history: source.history, recover: recover)
            try files.moveItem(at: staging, to: target)
        }

        let db = try ArchiveDatabase(regularFile(target), create: false)
        let state = try verify(db, owner: owner, published: names.contains(ready), recover: recover)
        checkedGenerations.insert(state.token)
        if !names.contains(ready) { try marker(ready, state.token) }
        if state.needsCleanup { cleanup(db, owner: owner) }
        return db
    }

    private func verify(_ db: ArchiveDatabase, owner: String, published: Bool, recover: Bool) throws
        -> (token: String, needsCleanup: Bool) {
        guard try db.scalar("PRAGMA user_version") == "1" else { throw Failure.unreadable }
        let rows = try db.rows("SELECT owner,generation,current_count,cleanup_pending FROM archive")
        guard rows.count == 1, rows[0][0] == owner, let generation = rows[0][1],
              try checked(generation) == generation, let count = Int(rows[0][2] ?? ""),
              rows[0][3] == "0" || rows[0][3] == "1" else { throw Failure.unreadable }
        let pending = rows[0][3] == "1"
        let token = owner + ":" + generation
        if published, try String(contentsOf: regularFile(path(owner + ".ready")), encoding: .utf8) != token {
            throw Failure.unreadable
        }
        if !checkedGenerations.contains(token) || !published || pending {
            guard try db.scalar("PRAGMA quick_check(1)") == "ok" else { throw Failure.unreadable }
        }
        // A crash can leave a durable marker but an unfinished cleanup. Verify the
        // published data again before removing the last recoverable legacy file.
        if !published || pending {
            try verifyHistory(db)
            if count >= 0 { _ = try RecordRepository.readScores(db) }
        }
        if count < 0 {
            guard count == -1, pending, try db.scalar("SELECT 1 FROM display_scores LIMIT 1") == nil,
                  try db.scalar("SELECT 1 FROM legacy_files WHERE name NOT GLOB 'history_identity_*' AND damaged>0 LIMIT 1") == "1"
            else { throw Failure.unreadable }
            guard recover else { throw Failure.corrupt }
        }
        return (token, count >= 0 && pending)
    }

    private func verifyHistory(_ db: ArchiveDatabase) throws {
        // Cleanup retries may follow newer syncs. Count only imported summaries.
        let totals = try db.rows("SELECT COUNT(*),COALESCE(SUM(baseline),0) FROM batches WHERE catalog='legacy' AND cn IS NOT NULL AND b35 IS NOT NULL AND b15 IS NOT NULL")
        guard try db.rows("SELECT COALESCE(SUM(valid),0),COALESCE(SUM(baselines),0) FROM legacy_files WHERE name GLOB 'history_identity_*'") == totals else {
            throw Failure.unreadable
        }
    }

    private func migrate(owner: String, db: ArchiveDatabase, scores: [URL], history: [URL], recover: Bool) throws {
        try db.transaction(owner: owner) { db in
            for sql in ArchiveSQL.schema { try db.run(sql) }
            for file in history where file.pathExtension != "tmp" {
                try SyncHistoryStore.importLegacy(regularFile(file), db: db, owner: owner)
            }
            try verifyHistory(db)
            let records = try importScores(scores, db: db, owner: owner)
            if records == nil && !recover { throw Failure.corrupt }
            try db.run("INSERT INTO archive VALUES(?,?,?,?)", [owner, UUID().uuidString.lowercased(),
                       records?.count ?? -1, scores.isEmpty && history.isEmpty ? 0 : 1])
            for record in records ?? [] {
                try RecordRepository.insertScore(record, seq: 0, db: db)
            }
            if let records {
                guard try RecordRepository.readScores(db) == records else { throw Failure.unreadable }
            }
            guard try db.scalar("PRAGMA quick_check") == "ok" else { throw Failure.unreadable }
        }
    }

    private struct LegacyRow: Decodable {
        let value: ProberRecord?
        init(from decoder: Decoder) { value = try? ProberRecord(from: decoder) }
    }

    /// A complete primary is authoritative. Partial files can fill only missing keys.
    /// Keep alternate valid rows inside the archive, with no invented counts or source.
    private func importScores(_ scores: [URL], db: ArchiveDatabase, owner: String) throws -> [ProberRecord]? {
        var selected: [String: ProberRecord] = [:]
        var complete = false, damaged = false
        for file in scores where file.pathExtension != "tmp" {
            let raw = try Data(contentsOf: regularFile(file))
            let rows = try? JSONDecoder().decode([LegacyRow].self, from: raw)
            let valid = rows?.compactMap(\.value) ?? []
            let bad = rows.map { $0.count - valid.count } ?? 1
            damaged = damaged || bad > 0
            let name = file.lastPathComponent.contains(owner) ? file.lastPathComponent :
                "v1" + file.lastPathComponent.drop(while: { $0 != "." })
            try db.run("INSERT INTO legacy_files VALUES(?,?,?,0)", [name, valid.count, bad])
            for record in ScoreSyncEngine.normalizeCachedRecords(valid) where !complete {
                if selected[record.id] == nil { selected[record.id] = record }
            }
            for (position, record) in valid.enumerated() where selected[record.id] != record {
                try db.run("INSERT INTO legacy_variants VALUES(?,?,?)", [name, position, try RecordRepository.encoded(record)])
            }
            // A committed [] is an authoritative empty snapshot. An empty spare
            // after a damaged primary cannot establish that the player had no scores.
            if bad == 0 && (!valid.isEmpty || (!damaged && file.pathExtension == "json")) { complete = true }
        }
        if selected.isEmpty && damaged && !complete { return nil }
        return ScoreSyncEngine.normalizeCachedRecords(Array(selected.values))
    }

    /// Cleanup is restartable. A storage error after cutover never enables the legacy reader.
    func cleanup(_ db: ArchiveDatabase, owner: String) {
        do {
            let old = try legacy(owner)
            for url in old.scores + old.history { try remove(url) }
            try remove(path(owner + ".v1"))
            try db.run("UPDATE archive SET cleanup_pending=0")
        } catch {
            SyncDiagnostics.shared.record(operation: "archive", message: "旧成绩文件清理未完成，下次打开档案时重试")
        }
    }

    func planDeletion(_ identityId: String) throws {
        let owner = try checked(identityId)
        try ensureDirectory()
        try marker(owner + ".delete", owner)
    }

    func delete(_ identityId: String) throws {
        let owner = try checked(identityId)
        try ensureDirectory()
        let old = try legacy(owner)
        for url in old.scores + old.history { try remove(url) }
        for file in try contents(root) where file.lastPathComponent.hasPrefix(owner + ".")
            && file.lastPathComponent != owner + ".delete" { try remove(file) }
        try remove(path(owner + ".delete"))
    }

    func recoverDeletions(activeIds: Set<String>, deleteSecrets: (String) -> Bool) throws -> Bool {
        try ensureDirectory()
        if files.fileExists(atPath: path("reset").path) {
            guard try Data(contentsOf: regularFile(path("reset"))) == Data("1".utf8) else { throw Failure.unreadable }
            if activeIds.isEmpty { try clearFiles() }
            else { try remove(path("reset")) }
        }
        var complete = true
        for url in try contents(root) where url.pathExtension == "delete" {
            do {
                let owner = try checked(url.deletingPathExtension().lastPathComponent)
                // A crash before credential metadata was committed leaves the old account intact.
                if activeIds.contains(owner) { try remove(url); continue }
                guard url.lastPathComponent == owner + ".delete", try Data(contentsOf: regularFile(url)) == Data(owner.utf8),
                      deleteSecrets(owner) else { throw Failure.unreadable }
                try delete(owner)
            } catch {
                // Leave this marker for retry without blocking other owners.
                complete = false
            }
        }
        return complete
    }

    func reset(clearCredentials: () -> Bool) throws {
        try ensureDirectory()
        try marker("reset", "1")
        guard clearCredentials() else { throw Failure.unreadable }
        try clearFiles()
    }

    private func clearFiles() throws {
        for file in try contents(directory) where file.lastPathComponent.hasPrefix("records_")
            || file.lastPathComponent.hasPrefix("history_identity_") { try remove(file) }
        for file in try contents(root) where file.lastPathComponent != "reset" { try remove(file) }
        try remove(path("reset"))
    }
}
