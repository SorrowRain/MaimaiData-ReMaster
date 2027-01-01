import Network
import SwiftUI

@main
struct StarfoldApp: App {
    @Environment(\.scenePhase) private var scenePhase
    // A hosted unit test must never open or migrate the phone's own accounts.
    // DataStore.init itself can migrate credentials, before bootstrap runs.
    @State private var store: DataStore? =
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil ? DataStore() : nil

    var body: some Scene {
        WindowGroup {
            if let store {
                MainTabView()
                    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                    .environment(store)
                    .environment(\.catalogRegion, store.serverRegion)
                    .task {
                        MaimaiAPI.clearLegacyProberCache()
                        await store.bootstrap()
                    }
                    .task(id: scenePhase == .active && store.automaticCatalogEnabled) {
                        guard scenePhase == .active, store.automaticCatalogEnabled else { return }
                        let monitor = NWPathMonitor()
                        let (paths, updates) = AsyncStream<Int?>.makeStream()
                        monitor.pathUpdateHandler = { path in
                            let route = path.availableInterfaces.first { path.usesInterfaceType($0.type) }
                            updates.yield(path.status == .satisfied ? (route?.index ?? 0) : nil)
                        }
                        monitor.start(queue: .main)
                        defer { monitor.cancel() }
                        for await route in paths {
                            guard !Task.isCancelled else { return }
                            store.catalogNetworkChanged(route: route)
                        }
                    }
                    .onChange(of: scenePhase) { _, newPhase in
                        guard newPhase == .active else {
                            store.catalogNetworkChanged(route: nil)
                            return
                        }
                        store.retryCredentialStoreIfNeeded()
                        Task { await store.checkAppUpdateIfNeeded(manual: false) }
                    }
            } else {
                Color.clear
            }
        }
    }
}
