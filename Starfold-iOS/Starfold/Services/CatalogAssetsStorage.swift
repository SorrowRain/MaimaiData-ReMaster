import Foundation

/// A pin always names the exact index tested at publication. A sparse update can keep
/// the offsets of an older ZIP and store just the new digests alongside it.
struct CatalogAssetPin: Codable, Sendable, Equatable {
    let version: Int64
    let index: CatalogObject
    let base: CatalogObject?
    // Partial installs keep one previous index, never a chain of older pins.
    let previous: CatalogObject?

    var valid: Bool {
        version > 0 && index.isValid && index.ext == "json"
            && (base.map { $0.isValid && $0.ext == "json" } ?? true)
            && (previous.map { base == nil && $0.isValid && $0.ext == "json" && $0 != index } ?? true)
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

    var version: Int64 {
        max(installed.values.reduce(0) { max($0, $1.version) }, singles.values.reduce(0) { max($0, $1.version) })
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
    }

    private struct Document: Decodable {
        let schemaVersion: Int
        let kind: String
        let pack: CatalogObject
        let items: [String: Item]
    }

    let kind: String
    let pack: CatalogObject
    let items: [String: Item]
    let offsets: [String: Int]

    init(_ data: Data, ref: CatalogObject, kind: String) throws {
        guard ref.isValid, ref.ext == "json", ref.matches(data) else { throw URLError(.badServerResponse) }
        let doc = try JSONDecoder().decode(Document.self, from: data)
        guard doc.schemaVersion == 1, !kind.isEmpty, doc.kind == kind,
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
        self.kind = kind
        self.pack = doc.pack
        self.items = doc.items
        self.offsets = offsets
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
    func damagedSingles(in partial: [CatalogAssetIndex], installed: [CatalogAssetIndex]) -> [(ref: CatalogObject, original: Bool)] {
        var present = inventory().files
        var damaged = [(CatalogObject, Bool)]()
        func check(_ ref: CatalogObject, original: Bool) {
            guard present.removeValue(forKey: url(ref, original: original)) != nil else { return }
            if let data = bytes(ref, original: original), ref.matches(data) { return }
            damaged.append((ref, original))
        }
        for index in partial {
            for item in index.items.values {
                check(item.thumb, original: false)
                check(item.original, original: true)
            }
        }
        for index in installed {
            for item in index.items.values { check(item.original, original: true) }
        }
        return damaged
    }

    enum Plan: Sendable {
        case usePack
        case patch([CatalogObject])
        case downloadPack(damaged: Bool)
    }

    func verifiedPack(_ index: CatalogAssetIndex) -> Bool {
        guard let data = bytes(index.pack) else { return false }
        return (try? index.verify(data)) != nil
    }

    func patchThumbnails(_ index: CatalogAssetIndex, base: CatalogAssetIndex) -> [CatalogObject] {
        var changed = [String: CatalogObject]()
        for item in index.items.values where base.offsets[item.thumb.sha256] == nil {
            changed[item.thumb.sha256] = item.thumb
        }
        return Array(changed.values)
    }

    func plan(_ index: CatalogAssetIndex, base: CatalogAssetIndex?) -> Plan {
        if verifiedPack(index) { return .usePack }
        guard let base else { return .downloadPack(damaged: false) }
        guard base.pack.sha256 != index.pack.sha256, verifiedPack(base) else {
            return .downloadPack(damaged: true)
        }

        let changed = patchThumbnails(index, base: base)
        // Bound both accumulated overlays and requests per refresh. Never fan out on a missing ZIP.
        guard changed.count <= max(1, index.offsets.count / 4) else { return .downloadPack(damaged: false) }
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

    /// Build the live set from all pins. If any index is unreadable, defer collection
    /// until repair can reconstruct the complete set.
    func obsolete(_ state: CatalogAssetState, indexes: [CatalogObject: CatalogAssetIndex],
                  active: Set<CatalogObject>, verified: [String: CatalogAssetPin]) -> [URL] {
        var keep: Set<URL> = [stateURL]
        for ref in active where ref.isValid && ref.ext == "json" { keep.insert(url(ref)) }
        for (kind, pin) in Array(state.installed) + Array(state.singles) {
            let base = pin.base.flatMap { indexes[$0] }
            if let ref = pin.base {
                guard let base, base.kind == kind else { return [] }
                keep.insert(url(ref))
                keep.insert(url(base.pack))
            }
            let covered = verified[kind] == pin && base.map { !state.damagedPacks.contains($0.pack.sha256) } == true
            for ref in [pin.index, pin.previous].compactMap({ $0 }) {
                guard let index = indexes[ref], index.kind == kind else { return [] }
                keep.insert(url(ref))
                for item in index.items.values {
                    // A loose file may be the only usable copy after pack damage.
                    if !covered || base?.offsets[item.thumb.sha256] == nil { keep.insert(url(item.thumb)) }
                    keep.insert(url(item.original, original: true))
                }
            }
        }
        return inventory().files.keys.filter { !keep.contains($0) }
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
