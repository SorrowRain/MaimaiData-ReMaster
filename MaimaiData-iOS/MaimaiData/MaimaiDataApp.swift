import SwiftUI

@main
struct MaimaiDataApp: App {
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
                    .onChange(of: scenePhase) { _, newPhase in
                        guard newPhase == .active else { return }
                        store.retryCredentialStoreIfNeeded()
                        Task { await store.checkAppUpdateIfNeeded(manual: false) }
                    }
            } else {
                Color.clear
            }
        }
    }
}
