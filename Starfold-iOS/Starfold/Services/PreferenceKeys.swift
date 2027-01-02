import Foundation

/// UserDefaults / Keychain key names used by DataStore.
enum PreferenceKeys {
    static let favorites = "favorite_ids"
    static let ratingModules = "rating_modules_v1"
    // Keep the existing opt-in when upgrading from the archive-only switch.
    static let dxFeaturesEnabled = "include_dx_score_changes"
    static let recommendPinnedCharts = "recommend_pinned_charts"
    static let recommendExcludedCharts = "recommend_excluded_charts"
    static let searchHistory = "search_history"
    static let activeProfileId = "active_score_profile_id"
    static let activeIdentityId = "active_player_identity_id"
    static let serverRegion = "server_region"
    static let cnCatalogSync = "cn_catalog_sync_ts"
    static let aliasesPending = "catalog_aliases_pending"
    static let aliasSync = "alias_sync_ts"
    static let plateSync = "plate_sync_ts"
    static let catalogDownloadsEnabled = "catalog_downloads_enabled"
    static let zetarakuSync = "zetaraku_sync_ts"
    static let chartStatsSync = "chart_stats_sync_ts"
    static let unknownSongCatalogRefresh = "unknown_song_catalog_refresh_ts"
    static let useDFNickname = "use_df_nickname"
    static let customNickname = "custom_nickname"
    static let lastVersionCheck = "last_version_check"
    static let lastVersionCheckIntl = "last_version_check_intl"
    static let lastVersionCheckJp = "last_version_check_jp"
    static let lastVersionCheckScopeId = "last_version_check_scope_id"
    static let lastVersionCheckIntlScopeId = "last_version_check_intl_scope_id"
    static let lastVersionCheckJpScopeId = "last_version_check_jp_scope_id"
    static let lastLevelCheck = "last_level_check"
    static let appUpdateCheck = "app_update_check_ts"
    static let ignoredAppUpdateVersion = "ignored_app_update_version"

    static let directConfigHighestVersion = "directConfigHighestVersion"
    static let directConfigLastCheck = "directConfigLastCheck"
    static let directConfigLastForcedRefresh = "directConfigLastForcedRefresh"
    static let directConfigEtag = "directConfigEtag"

    static let bootstrapLastCheck = "bootstrapLastCheck"
    static let bootstrapEtag = "bootstrapEtag"
    static let bootstrapHighestConfigVersion = "bootstrapHighestConfigVersion"
    static let bootstrapDismissedKeys = "bootstrapDismissedKeys"
    // Earlier iOS builds only persisted this key when the user changed the setting.
    static let enableAnonymousTelemetry = "enableAnonymousTelemetry"
    static let activeMetricUtcDay = "activeMetricUtcDay"
    static let activeMetricUtcWeek = "activeMetricUtcWeek"
    static let activeMetricUtcMonth = "activeMetricUtcMonth"
    static let feedbackLastSubmittedAt = "feedbackLastSubmittedAt"

    // Legacy single-provider keys retained strictly for one-time migration
    static let savedAccounts = "saved_accounts"
    static let username = "df_username"
    static let password = "df_password"
    static let cookie = "df_cookie"
    static let dfNickname = "df_nickname"
}

extension PreferenceKeys {
    /// Default values for boolean settings (registered once at launch).
    static func registerDefaults(in defaults: UserDefaults) {
        defaults.register(defaults: [
            useDFNickname: true
        ])
    }

    /// Only a stored Boolean is a decision. Missing values keep statistics off until the user answers.
    static func anonymousTelemetryChoice(in defaults: UserDefaults) -> Bool? {
        guard let value = defaults.object(forKey: enableAnonymousTelemetry) as? NSNumber,
              CFGetTypeID(value) == CFBooleanGetTypeID() else { return nil }
        return value.boolValue
    }

    static func isAnonymousTelemetryEnabled(in defaults: UserDefaults) -> Bool {
        anonymousTelemetryChoice(in: defaults) == true
    }

    /// Search and alias capabilities are always on; drop the values that older
    /// versions persisted for their removed toggles.
    static func removeRetiredKeys(in defaults: UserDefaults) {
        for key in ["enable_show_alias", "enable_alias_search", "enable_charter_search"] {
            defaults.removeObject(forKey: key)
        }
    }
}
