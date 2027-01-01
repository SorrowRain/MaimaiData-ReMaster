import Foundation

/// A pin always names the exact index tested at publication. A sparse update can keep
/// the offsets of an older ZIP and store just the new digests alongside it.
struct CatalogAssetPin: Codable, Sendable, Equatable {
    let version: Int64
    let index: CatalogObject
    let base: CatalogObject?
    // Partial installs keep one previous index, never a chain of older pins.
    let previous: CatalogObject?
    // An old full ZIP can supply a new subset, or the reverse after rollback.
    var baseSupplement: Bool?
    var supplement: Bool?
    var bindingExpiresAt: Date?

    func physical(_ index: CatalogAssetIndex?) -> CatalogAssetIndex? {
        baseSupplement == true ? index?.supplement?.subset : index
    }

    var valid: Bool {
        version > 0 && index.isValid && index.ext == "json"
            && (base.map { $0.isValid && $0.ext == "json" } ?? true)
            && (previous.map { base == nil && $0.isValid && $0.ext == "json" && $0 != index } ?? true)
    }
}

/// Remember the two signed references together, even if only one single was cached.
/// This is a lookup hint, never evidence that either ZIP is installed.
struct CatalogCoverBinding: Codable, Sendable, Equatable {
    let jacket: CatalogObject
    let overseas: CatalogObject
    let expiresAt: Date?
    let version: Int64?

    init?(_ release: CatalogRelease) {
        guard let domestic = release.resources["jacket"], let foreign = release.resources["overseas"] else { return nil }
        jacket = domestic
        overseas = foreign
        expiresAt = release.expiresAt
        version = release.configVersion
    }

    func sameIndexes(as other: CatalogCoverBinding?) -> Bool {
        jacket == other?.jacket && overseas == other?.overseas
    }

    init(jacket: CatalogObject, overseas: CatalogObject, expiresAt: Date?) {
        self.jacket = jacket
        self.overseas = overseas
        self.expiresAt = expiresAt
        version = nil
    }
}

struct CatalogAssetState: Codable, Sendable, Equatable {
    var installed: [String: CatalogAssetPin] = [:]
    // A single must work offline even if the first pack is still downloading or failed.
    // It has its own pointer and can never replace a complete installation.
    var singles: [String: CatalogAssetPin] = [:]
    // Preserve the denominator for unrequested groups when Settings is opened offline.
    var counts: [String: Int] = [:]
    var damagedPacks: Set<String> = []
    // A first download can fail after validating the binding, before a ZIP is installed.
    var supplementTarget: CatalogObject?
    var singleBinding: CatalogCoverBinding?

    var version: Int64 {
        max(installed.values.reduce(0) { max($0, $1.version) }, singles.values.reduce(0) { max($0, $1.version) })
    }

    func pendingSupplement(in release: CatalogRelease?) -> CatalogObject? {
        guard let target = supplementTarget, target.isValid, target.ext == "json",
              let jacket = installed["jacket"], installed["overseas"] == nil else { return nil }
        if let release, release.resources["jacket"] != jacket.index || release.resources["overseas"] != target { return nil }
        return target
    }

    func coverBinding() -> CatalogCoverBinding? {
        if let singleBinding, let version = singleBinding.version,
           version >= max(current("jacket")?.version ?? 0, current("overseas")?.version ?? 0) { return singleBinding }
        if singles["overseas"] != nil || (singles["jacket"] != nil && singleBinding != nil) { return singleBinding }
        guard let jacket = installed["jacket"] else { return nil }
        if let target = pendingSupplement(in: nil) {
            return CatalogCoverBinding(jacket: jacket.index, overseas: target, expiresAt: singleBinding?.expiresAt)
        }
        guard let overseas = installed["overseas"], overseas.version == jacket.version else { return nil }
        return CatalogCoverBinding(jacket: jacket.index, overseas: overseas.index, expiresAt: overseas.bindingExpiresAt)
    }

    // The installed pair must be intact. Newer indexes are checked per image by the reader.
    func sharedJacket() -> CatalogAssetPin? {
        guard let overseas = installed["overseas"], overseas.supplement == true,
              let jacket = installed["jacket"], jacket.version == overseas.version,
              jacket.supplement != true, jacket.baseSupplement != true else { return nil }
        return jacket
    }

    func current(_ kind: String) -> CatalogAssetPin? { singles[kind] ?? installed[kind] }

    func candidates(_ kind: String) -> [CatalogObject] {
        let single = singles[kind]
        return [single?.index, single?.previous, installed[kind]?.index].compactMap { $0 }
    }
}

struct CatalogAssetIndex: Sendable {
    struct Item: Decodable, Sendable {
        let original: CatalogObject
        let thumb: CatalogObject
        let offset: Int

        func sameArt(as other: Item?) -> Bool { thumb == other?.thumb && original == other?.original }
    }

    private struct Document: Decodable {
        let schemaVersion: Int
        let kind: String
        let pack: CatalogObject
        let items: [String: Item]
        let supplement: OptionalSupplement?
    }

    // Optional metadata must not make the complete signed index unusable.
    private struct OptionalSupplement: Decodable {
        struct Fields: Decodable {
            let schemaVersion: Int
            let jacketSha256: String
            let pack: CatalogObject
            let offsets: [String: Int]
            let shared: [String: String]
        }
        let fields: Fields?
        init(from decoder: Decoder) { fields = try? Fields(from: decoder) }
    }

    final class Supplement: Sendable {
        let jacketSha256: String
        let shared: [String: String]
        let subset: CatalogAssetIndex

        func matches(_ ref: CatalogObject, jacket: CatalogAssetIndex) -> Bool {
            jacket.kind == "jacket" && jacketSha256 == ref.sha256 && shared.values.allSatisfy { jacket.items[$0] != nil }
        }

        fileprivate init?(jacketSha256: String, pack: CatalogObject, offsets: [String: Int],
                          shared: [String: String], items: [String: Item]) {
            guard pack.isValid, pack.ext == "zip", pack.count == nil || pack.count == offsets.count,
                  !shared.isEmpty, Set(shared.values).count == shared.count,
                  offsets.count + shared.count == items.count,
                  shared.keys.allSatisfy({ items[$0] != nil && offsets[$0] == nil }) else { return nil }
            var rows = [String: Item]()
            for (id, offset) in offsets {
                guard let item = items[id], offset >= 0, offset <= pack.bytes - item.thumb.bytes else { return nil }
                rows[id] = Item(original: item.original, thumb: item.thumb, offset: offset)
            }
            self.jacketSha256 = jacketSha256
            self.shared = shared
            subset = CatalogAssetIndex(pack: pack, items: rows)
        }
    }

    let supplement: Supplement?
    let kind: String
    let pack: CatalogObject
    let items: [String: Item]
    let offsets: [String: Int]

    func shares(_ filename: String, with jacketID: String, in binding: CatalogCoverBinding) -> Bool {
        supplement?.jacketSha256 == binding.jacket.sha256 && supplement?.shared[filename] == jacketID
    }

    private init(pack: CatalogObject, items: [String: Item]) {
        kind = "overseas"
        self.pack = pack
        self.items = items
        offsets = items.values.reduce(into: [:]) { $0[$1.thumb.sha256] = $1.offset }
        supplement = nil
    }

    init(_ data: Data, ref: CatalogObject, kind: String) throws {
        guard ref.isValid, ref.ext == "json", ref.matches(data) else { throw URLError(.badServerResponse) }
        let doc = try JSONDecoder().decode(Document.self, from: data)
        guard doc.schemaVersion == 1, !kind.isEmpty, doc.kind == kind,
              kind != "jacket" || Self.unambiguous(data),
              doc.pack.isValid, doc.pack.ext == "zip", !doc.items.isEmpty,
              ref.count == nil || ref.count == doc.items.count else { throw URLError(.cannotParseResponse) }

        var offsets = [String: Int]()
        for (id, item) in doc.items {
            guard !id.isEmpty, kind == "overseas" || (id.utf8.allSatisfy { (48...57).contains($0) }
                                                  && (id == "0" || !id.hasPrefix("0"))),
                  item.original.isCatalogImage, item.thumb.isCatalogImage,
                  item.offset >= 0, item.offset <= doc.pack.bytes - item.thumb.bytes else {
                throw URLError(.cannotParseResponse)
            }
            offsets[item.thumb.sha256] = item.offset
        }
        if kind == "overseas", let extra = doc.supplement?.fields, extra.schemaVersion == 1,
           Self.unambiguous(data) {
            supplement = Supplement(jacketSha256: extra.jacketSha256, pack: extra.pack,
                                    offsets: extra.offsets, shared: extra.shared, items: doc.items)
        } else {
            supplement = nil
        }
        self.kind = kind
        self.pack = doc.pack
        self.items = doc.items
        self.offsets = offsets
    }

    // Decoders can silently coalesce duplicate keys. Scan the already parsed JSON
    // before opting into the extension, decoding escaped keys for comparison.
    private static func unambiguous(_ data: Data) -> Bool {
        let bytes = Array(data)
        var keys = [Set<String>]()
        var inSupplement = false
        var i = 0
        while i < bytes.count {
            let token = bytes[i]
            i += 1
            switch token {
            case 123: keys.append([])
            case 125:
                guard keys.popLast() != nil else { return false }
                if keys.count == 1 { inSupplement = false }
            case 34:
                let start = i
                var escaped = false
                while i < bytes.count && bytes[i] != 34 {
                    if bytes[i] == 92 { escaped = true; i += 1 }
                    i += 1
                }
                let end = i
                i += 1
                while i < bytes.count && bytes[i] <= 32 { i += 1 }
                guard i < bytes.count, bytes[i] == 58 else { continue }
                let key: String? = escaped
                    ? (try? JSONDecoder().decode(String.self, from: Data(bytes[(start - 1)...end])))
                    : String(decoding: bytes[start..<end], as: UTF8.self)
                guard let key, !keys.isEmpty, keys[keys.count - 1].insert(key).inserted else { return false }
                if keys.count == 1 { inSupplement = key == "supplement" }
            case 46, 69, 101:
                // JSONDecoder also accepts 1.0 and 1e0 as integer offsets.
                if inSupplement && i > 1 && (48...57).contains(bytes[i - 2]) { return false }
            default: break
            }
        }
        return keys.isEmpty
    }

    /// ZIP_STORED. No archive member name or upstream id is ever interpreted as a path.
    func verify(_ data: Data) throws {
        guard pack.matches(data) else { throw URLError(.badServerResponse) }
        for item in items.values {
            let start = data.startIndex + item.offset
            guard item.thumb.matches(data[start..<(start + item.thumb.bytes)]) else {
                throw URLError(.cannotDecodeContentData)
            }
        }
    }
}

private extension CatalogObject {
    var isCatalogImage: Bool { isValid && (ext == "png" || ext == "jpg" || ext == "webp") }
}

struct CatalogAssetFiles: Sendable {
    let directory: URL
    let originals: URL
    var observeVerification: @Sendable () -> Void = {}

    private var stateURL: URL { directory.appending(path: "installed.json") }

    func url(_ ref: CatalogObject, original: Bool = false) -> URL {
        (original ? originals : directory).appending(path: "\(ref.sha256).\(ref.ext)")
    }

    func loadState() -> CatalogAssetState {
        guard let size = try? stateURL.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 1_048_576,
              let data = try? Data(contentsOf: stateURL),
              var state = try? JSONDecoder().decode(CatalogAssetState.self, from: data) else { return .init() }
        state.installed = state.installed.filter { $0.value.valid && $0.value.base != nil }
        state.singles = state.singles.filter {
            $0.value.valid && $0.value.base == nil && $0.value.version > (state.installed[$0.key]?.version ?? 0)
        }
        state.counts = state.counts.filter { (0...Int(Int32.max)).contains($0.value) }
        return state
    }

    func save(_ state: CatalogAssetState) throws {
        try write(JSONEncoder().encode(state), to: stateURL)
    }

    func write(_ data: Data, to file: URL) throws {
        var root = directory
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try root.setResourceValues(values)
        try data.write(to: file, options: .atomic)
    }

    func localIndex(_ ref: CatalogObject, kind: String) -> CatalogAssetIndex? {
        guard let data = bytes(ref) else { return nil }
        return try? CatalogAssetIndex(data, ref: ref, kind: kind)
    }

    private func bytes(_ ref: CatalogObject, original: Bool = false) -> Data? {
        guard ref.isValid else { return nil }
        let file = url(ref, original: original)
        guard (try? file.resourceValues(forKeys: [.fileSizeKey]).fileSize) == ref.bytes else { return nil }
        return try? Data(contentsOf: file, options: .mappedIfSafe)
    }

    func packedImage(_ ref: CatalogObject, pack: CatalogObject, offset: Int) -> Data? {
        guard offset >= 0, offset <= pack.bytes - ref.bytes,
              let file = try? FileHandle(forReadingFrom: url(pack)) else { return nil }
        defer { try? file.close() }
        guard (try? file.seek(toOffset: UInt64(offset))) != nil,
              let data = try? file.read(upToCount: ref.bytes), ref.matches(data) else { return nil }
        return data
    }

    func looseImage(_ ref: CatalogObject, original: Bool) -> Data? {
        guard let data = bytes(ref, original: original), ref.matches(data) else { return nil }
        if original {
            try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url(ref, original: true).path)
        }
        return data
    }

    /// Packs cover thumbnails only. Check existing originals without touching their LRU timestamps.
    func damagedSingles(in partial: [CatalogAssetIndex], installed: [CatalogAssetIndex],
                        covered: [String: CatalogAssetIndex]) -> [(ref: CatalogObject, original: Bool)] {
        var present = inventory().files
        var damaged = [(CatalogObject, Bool)]()
        func check(_ ref: CatalogObject, original: Bool) {
            guard present.removeValue(forKey: url(ref, original: original)) != nil else { return }
            if let data = bytes(ref, original: original), ref.matches(data) { return }
            damaged.append((ref, original))
        }
        for index in partial {
            for item in index.items.values {
                if covered[index.kind]?.offsets[item.thumb.sha256] == nil { check(item.thumb, original: false) }
                check(item.original, original: true)
            }
        }
        for index in installed {
            for item in index.items.values { check(item.original, original: true) }
        }
        return damaged
    }

    enum Plan: Sendable {
        case useFull
        case usePack
        case patch([CatalogObject])
        case downloadPack(damaged: Bool)
    }

    func verifiedPack(_ index: CatalogAssetIndex) -> Bool {
        guard let data = bytes(index.pack) else { return false }
        observeVerification()
        return (try? index.verify(data)) != nil
    }

    func present(_ pack: CatalogObject, damaged: Set<String>) -> Bool {
        !damaged.contains(pack.sha256) && (try? url(pack).resourceValues(forKeys: [.fileSizeKey]).fileSize) == pack.bytes
    }

    // The pin already verified all ZIP ranges. Sparse overlays live independently.
    func available(_ target: CatalogAssetIndex, base: CatalogAssetIndex, damaged: Set<String>) -> Bool {
        guard present(base.pack, damaged: damaged) else { return false }
        return target.pack == base.pack || patchThumbnails(target, base: base).allSatisfy {
            looseImage($0, original: false) != nil
        }
    }

    func patchThumbnails(_ index: CatalogAssetIndex, base: CatalogAssetIndex) -> [CatalogObject] {
        var changed = [String: CatalogObject]()
        for item in index.items.values where base.offsets[item.thumb.sha256] == nil {
            changed[item.thumb.sha256] = item.thumb
        }
        return Array(changed.values)
    }

    private func sparseOverlay(_ index: CatalogAssetIndex, base: CatalogAssetIndex) -> [CatalogObject]? {
        let changed = patchThumbnails(index, base: base)
        return changed.count <= max(1, index.offsets.count / 4) ? changed : nil
    }

    func plan(_ index: CatalogAssetIndex, base: CatalogAssetIndex?) -> Plan {
        if verifiedPack(index) { return .usePack }
        guard let base else { return .downloadPack(damaged: false) }
        guard base.pack.sha256 != index.pack.sha256, verifiedPack(base) else {
            return .downloadPack(damaged: true)
        }

        // Bound both accumulated overlays and requests per refresh. Never fan out on a missing ZIP.
        guard let changed = sparseOverlay(index, base: base) else { return .downloadPack(damaged: false) }
        let missing = changed.filter { looseImage($0, original: false) == nil }
        guard missing.count <= 32, missing.reduce(0, { $0 + $1.bytes }) < index.pack.bytes else {
            return .downloadPack(damaged: false)
        }
        return .patch(missing)
    }

    struct Inventory: Sendable {
        var files: [URL: Int] = [:]
        var originalBytes: Int64 = 0
        var thumbnailBytes: Int64 = 0
    }

    func inventory(verifyLoose: Bool = false) -> Inventory {
        var result = Inventory()
        for folder in [directory, originals] {
            let files = (try? FileManager.default.contentsOfDirectory(
                at: folder, includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey]
            )) ?? []
            for file in files {
                guard let values = try? file.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
                      values.isRegularFile == true, let size = values.fileSize else { continue }
                if folder == originals { result.originalBytes += Int64(size) }
                else { result.thumbnailBytes += Int64(size) }
                if verifyLoose, folder == directory, ["jpg", "png", "webp"].contains(file.pathExtension) {
                    let ref = CatalogObject(sha256: file.deletingPathExtension().lastPathComponent,
                                            bytes: size, ext: file.pathExtension)
                    if looseImage(ref, original: false) == nil { continue }
                }
                // Directory enumeration may expand /var to /private/var. Use exactly the
                // same parent as url(_:) before comparing files for accounting or eviction.
                result.files[folder.appending(path: file.lastPathComponent)] = size
            }
        }
        return result
    }

    private func legacyList(_ ref: CatalogObject) -> URL {
        directory.appending(path: "unresolved-\(ref.sha256).json")
    }

    // Collectible installations are frozen. Only files already present when the
    // index disappeared can belong to that installation. Save those names before
    // staging new covers, and retire the list once the exact index is readable.
    func legacyFiles(_ ref: CatalogObject) -> Set<String>? {
        let list = legacyList(ref)
        if let data = try? Data(contentsOf: list),
           let names = try? JSONDecoder().decode(Set<String>.self, from: data) { return names }
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: directory.path) else { return nil }
        let candidates = Set(names.filter { !$0.hasSuffix(".json") })
        try? write(JSONEncoder().encode(candidates), to: list)
        return candidates
    }

    func obsolete(_ state: CatalogAssetState, indexes: [CatalogObject: CatalogAssetIndex],
                  active: Set<CatalogObject>, verified: [String: CatalogAssetPin],
                  targets: [String: CatalogObject]) -> [URL] {
        var keep: Set<URL> = [stateURL]
        var legacy = Set<String>()
        var keepOriginals = false, keepThumbnails = false
        func protect(_ ref: CatalogObject) -> Bool {
            let list = legacyList(ref)
            if keep.contains(list) { return true }
            guard let names = legacyFiles(ref) else { return false }
            legacy.formUnion(names)
            keep.insert(list)
            return true
        }
        for ref in active where ref.isValid && ref.ext == "json" { keep.insert(url(ref)) }
        // A failed pair has no installation pins for its replacement. Derive the
        // bounded retry set from just the current signed indexes, even after restart.
        // plan() revalidates every file before it can participate in a publication.
        if state.sharedJacket() != nil, let jacket = targets["jacket"] {
            let domestic = indexes[jacket] ?? localIndex(jacket, kind: "jacket")
            for kind in ["jacket", "overseas"] {
                guard let ref = targets[kind], let pin = state.installed[kind],
                      pin.index != ref || (pin.base != ref && verified[kind] != pin),
                      let base = pin.physical(pin.base.flatMap({ indexes[$0] })),
                      let full = indexes[ref] ?? localIndex(ref, kind: kind), full.kind == kind else { continue }
                let target: CatalogAssetIndex
                if let extra = full.supplement, let domestic, extra.matches(jacket, jacket: domestic) {
                    target = extra.subset
                } else { target = full }
                keep.insert(url(target.pack))
                for thumb in sparseOverlay(target, base: base) ?? [] { keep.insert(url(thumb)) }
            }
        }
        for (kind, pin) in Array(state.installed) + Array(state.singles) {
            let base = pin.physical(pin.base.flatMap { indexes[$0] })
            if let ref = pin.base {
                keep.insert(url(ref))
                if let base, base.kind == kind { keep.insert(url(base.pack)) }
                else if kind == "jacket" || kind == "overseas" || !protect(ref) { return [] }
            }
            let covered = verified[kind] == pin && base.map { !state.damagedPacks.contains($0.pack.sha256) } == true
            for ref in [pin.index, pin.previous].compactMap({ $0 }) {
                keep.insert(url(ref))
                guard let index = indexes[ref], index.kind == kind else {
                    keepOriginals = true
                    if pin.base == nil || kind == "jacket" || kind == "overseas" { keepThumbnails = true }
                    else if !protect(ref) { return [] }
                    continue
                }
                for item in index.items.values {
                    // A loose file may be the only usable copy after pack damage.
                    if !covered || base?.offsets[item.thumb.sha256] == nil { keep.insert(url(item.thumb)) }
                    keep.insert(url(item.original, original: true))
                }
            }
        }
        return inventory().files.keys.filter { file in
            if keep.contains(file) || legacy.contains(file.lastPathComponent) { return false }
            if file.deletingLastPathComponent().path == originals.path { return !keepOriginals }
            return !keepThumbnails || file.pathExtension == "zip" || file.pathExtension == "json"
        }
    }

    func trimOriginals(limit: Int64, keeping newest: URL) -> Int64 {
        let keys: Set<URLResourceKey> = [.contentModificationDateKey, .fileSizeKey]
        let urls = (try? FileManager.default.contentsOfDirectory(
            at: originals, includingPropertiesForKeys: Array(keys)
        )) ?? []
        let files = urls.compactMap { url -> (URL, Date, Int64)? in
            guard let info = try? url.resourceValues(forKeys: keys), let size = info.fileSize else { return nil }
            return (url, info.contentModificationDate ?? .distantPast, Int64(size))
        }
        var total = files.reduce(Int64(0)) { $0 + $1.2 }
        if total > limit {
            for file in files.sorted(by: { $0.1 < $1.1 }) {
                if total <= limit * 8 / 10 { break }
                if file.0.lastPathComponent == newest.lastPathComponent { continue }
                if (try? FileManager.default.removeItem(at: file.0)) != nil { total -= file.2 }
            }
        }
        return total
    }
}
