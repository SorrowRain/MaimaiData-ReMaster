import Foundation

/// All channels of a player share the score archive. Any binding change invalidates
/// every writer for that player, even a refresh already inside a detached task.
final class SyncGenerations: @unchecked Sendable {
    private let lock = NSLock()
    private var revision: UInt64 = 0
    private var changes: [String: UInt64] = [:]
    private var reset: UInt64 = 0

    struct Ticket: Sendable {
        fileprivate let owner: SyncGenerations
        fileprivate let revision: UInt64
        fileprivate let target: String?

        let batchId = UUID().uuidString.lowercased()

        /// Validation and the actual durable write form one critical section.
        func commit<T>(for id: String?, _ write: () throws -> T) throws -> T {
            try owner.lock.withLock {
                let key = id?.lowercased()
                let changed = key.map { owner.changes[$0, default: 0] } ?? owner.revision
                guard owner.reset <= revision, changed <= revision, target == nil || target == key else {
                    throw CancellationError()
                }
                return try write()
            }
        }

        func check(_ id: String?) throws { try commit(for: id) {} }
    }

    @TaskLocal static var current: Ticket?

    func capture(_ id: String?) -> Ticket {
        lock.withLock { Ticket(owner: self, revision: revision, target: id?.lowercased()) }
    }

    func invalidate(_ id: String?) {
        lock.withLock {
            revision += 1
            if let id { changes[id.lowercased()] = revision }
            else { reset = revision; changes.removeAll() }
        }
    }
}

/// Store-owned tasks outlive the awaiting view. A destructive mutation revokes
/// its writer and drains it, including independent login cleanup, before deletion.
@MainActor
final class SyncCoordinator {
    let generations = SyncGenerations()
    private var active: (id: String?, cancel: () -> Void, join: () async -> Void)?
    private(set) var mutating = false
    var busy: Bool { active != nil || mutating }

    func run<T>(id: String?, binding: Bool = false,
                work: @escaping @MainActor () async throws -> T) async throws -> T {
        guard !busy else { throw MaimaiAPIError.syncInProgress }
        if binding { generations.invalidate(id) }
        let ticket = generations.capture(id)
        let task = Task { @MainActor in
            defer { active = nil }
            return try await SyncGenerations.$current.withValue(ticket) {
                try Task.checkCancellation()
                let value = try await work()
                try Task.checkCancellation()
                return value
            }
        }
        active = (id, { task.cancel() }, { _ = await task.result })
        return try await task.value
    }

    func mutate<T>(id: String?, _ change: () async throws -> T) async throws -> T {
        guard !mutating else { throw MaimaiAPIError.syncInProgress }
        mutating = true
        defer { mutating = false }
        let pending = active
        let affected = id == nil || pending?.id == nil || pending?.id == id
        generations.invalidate(pending != nil && pending?.id == nil ? nil : id)
        if affected {
            pending?.cancel()
            await pending?.join()
        }
        return try await change()
    }
}
