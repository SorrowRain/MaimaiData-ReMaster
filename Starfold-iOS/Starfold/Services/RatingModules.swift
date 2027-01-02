import Foundation

/// Practice goals and the manual list belong to the active chart catalogue.
/// Recommendation exclusions follow the profile across regions.
struct RatingModules: Codable, Equatable {
    struct Plan: Codable, Equatable {
        var pinned: Set<String> = []
        var excluded: Set<String> = []

        mutating func set(_ status: RecommendPlanStatus, key: String) {
            pinned.remove(key)
            excluded.remove(key)
            switch status {
            case .pinned: pinned.insert(key)
            case .excluded: excluded.insert(key)
            case .none: break
            }
        }
    }

    private struct GuestTransfer: Codable, Equatable {
        let identity: String
        let region: MaimaiConstants.ServerRegion
    }

    private var pendingTransfer: GuestTransfer?
    private var inherited = false
    private var plans: [String: Plan] = [:]
    private var boards: [String: RatingBoard] = [:]

    static func scope(_ identity: String?, _ region: MaimaiConstants.ServerRegion) -> String {
        (identity?.lowercased() ?? "guest") + "/" + region.rawValue
    }

    /// Snapshot the previous device preferences for *existing* profiles only. Keep
    /// the old keys intact for the stable build. Empty plans must stay empty.
    mutating func inherit(profiles: [String], pinned: Set<String>, excluded: Set<String>) {
        guard !inherited else { return }
        inherited = true
        guard !pinned.isEmpty || !excluded.isEmpty else { return }
        let plan = Plan(pinned: pinned, excluded: excluded.subtracting(pinned))
        for id in profiles where plans[id.lowercased()] == nil {
            plans[id.lowercased()] = plan
        }
    }

    func plan(for identity: String?) -> Plan {
        guard let identity else { return Plan() }
        return plans[identity.lowercased()] ?? Plan()
    }

    func board(for scope: String) -> RatingBoard {
        boards[scope] ?? RatingBoard()
    }

    mutating func update(_ scope: String, change: (inout RatingBoard) -> Void) {
        var value = board(for: scope)
        change(&value)
        boards[scope] = value == RatingBoard() ? nil : value
    }

    mutating func updatePlan(_ identity: String, change: (inout Plan) -> Void) {
        var value = plan(for: identity)
        change(&value)
        plans[identity.lowercased()] = value
    }

    /// Old pins belonged to the profile. Seed every region once, then allow each
    /// list to evolve independently. A single old bookmark stays in its own region.
    mutating func upgradeQueues(region: MaimaiConstants.ServerRegion, songsById: [Int: SongData]) {
        for (identity, plan) in plans where !plan.pinned.isEmpty {
            for server in MaimaiConstants.ServerRegion.allCases {
                update(Self.scope(identity, server)) { board in
                    var list = board.waiting
                    list.bind(plan.pinned, songsById: server == region ? songsById : [:])
                    board.setWaiting(list)
                }
            }
            plans[identity]?.pinned.removeAll()
        }
        for (scope, board) in boards where scope.hasSuffix("/" + region.rawValue) {
            var list = board.waiting
            guard board.next != nil || !list.unresolved.isEmpty else { continue }
            list.bind([], songsById: songsById)
            update(scope) { $0.setWaiting(list) }
        }
    }

    /// Record only the intended destination. The original list stays intact until the
    /// first profile is confirmed in the credential store, including after a restart.
    mutating func prepareGuestQueue(for identity: String, region: MaimaiConstants.ServerRegion) {
        pendingTransfer = board(for: Self.scope(nil, region)).waiting.isEmpty ? nil
            : GuestTransfer(identity: identity.lowercased(), region: region)
    }

    mutating func finishGuestQueue(profiles: [String]) {
        guard let transfer = pendingTransfer else { return }
        pendingTransfer = nil
        guard profiles.contains(where: { $0.lowercased() == transfer.identity }) else { return }
        adoptGuestQueue(for: transfer.identity, region: transfer.region)
    }

    /// Transfer the guest list after the first binding, never on ordinary profile switches.
    mutating func adoptGuestQueue(for identity: String, region: MaimaiConstants.ServerRegion) {
        let source = Self.scope(nil, region)
        let target = Self.scope(identity, region)
        let guest = board(for: source).waiting
        guard !guest.isEmpty else { return }
        update(target) { board in
            var queue = board.waiting
            queue.merge(guest)
            board.setWaiting(queue)
        }
        update(source) { $0.setWaiting(PlayQueue()) }
    }

    mutating func forget(_ identity: String) {
        let id = identity.lowercased()
        if pendingTransfer?.identity == id { pendingTransfer = nil }
        plans.removeValue(forKey: id)
        boards = boards.filter { !$0.key.hasPrefix(id + "/") }
    }

    mutating func resetProfiles() {
        inherited = true
        pendingTransfer = nil
        plans = [:]
        boards = boards.filter { $0.key.hasPrefix("guest/") }
    }

    static func restore(_ data: Data?) -> Self? {
        guard let data else { return Self() }
        return try? JSONDecoder().decode(Self.self, from: data)
    }
}
