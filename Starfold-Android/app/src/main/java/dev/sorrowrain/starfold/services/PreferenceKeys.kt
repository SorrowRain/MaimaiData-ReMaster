package dev.sorrowrain.starfold.services

import android.content.SharedPreferences

/**
 * SharedPreferences & credential key names used by [DataStore] and [AccountCredentialStore].
 * Matches iOS `PreferenceKeys.swift` 1:1.
 */
object PreferenceKeys {
    const val PREFS_NAME = "maimaidata_prefs"

    const val favorites = "favorite_ids"
    const val ratingModules = "rating_modules_v1"
    // Keep the existing opt-in when upgrading from the archive-only switch.
    const val dxFeaturesEnabled = "include_dx_score_changes"
    const val recommendPinnedCharts = "recommend_pinned_charts"
    const val recommendExcludedCharts = "recommend_excluded_charts"
    const val searchHistory = "search_history"
    const val activeProfileId = "active_score_profile_id"
    const val activeIdentityId = "active_player_identity_id"
    const val serverRegion = "server_region"
    const val cnCatalogSync = "cn_catalog_sync_ts"
    const val aliasesPending = "catalog_aliases_pending"
    const val aliasSync = "alias_sync_ts"
    const val plateSync = "plate_sync_ts"
    const val catalogDownloadsEnabled = "catalog_downloads_enabled"
    const val zetarakuSync = "zetaraku_sync_ts"
    const val chartStatsSync = "chart_stats_sync_ts"
    const val unknownSongCatalogRefresh = "unknown_song_catalog_refresh_ts"
    const val useDFNickname = "use_df_nickname"
    const val customNickname = "custom_nickname"
    const val lastVersionCheck = "last_version_check"
    const val lastVersionCheckIntl = "last_version_check_intl"
    const val lastVersionCheckJp = "last_version_check_jp"
    const val lastVersionCheckScopeId = "last_version_check_scope_id"
    const val lastVersionCheckIntlScopeId = "last_version_check_intl_scope_id"
    const val lastVersionCheckJpScopeId = "last_version_check_jp_scope_id"
    const val lastLevelCheck = "last_level_check"
    const val appUpdateCheck = "app_update_check_ts"
    const val ignoredAppUpdateVersion = "ignored_app_update_version"

    const val directConfigHighestVersion = "directConfigHighestVersion"
    const val directConfigLastCheck = "directConfigLastCheck"
    const val directConfigLastForcedRefresh = "directConfigLastForcedRefresh"
    const val directConfigEtag = "directConfigEtag"

    const val bootstrapLastCheck = "bootstrapLastCheck"
    const val bootstrapEtag = "bootstrapEtag"
    const val bootstrapHighestConfigVersion = "bootstrapHighestConfigVersion"
    const val bootstrapDismissedKeys = "bootstrapDismissedKeys"
    // Earlier Android builds wrote true to enableAnonymousTelemetry even without user action.
    private const val legacyTelemetry = "enableAnonymousTelemetry"
    const val anonymousTelemetryOptIn = "anonymousTelemetryOptIn"
    const val activeMetricUtcDay = "activeMetricUtcDay"
    const val activeMetricUtcWeek = "activeMetricUtcWeek"
    const val activeMetricUtcMonth = "activeMetricUtcMonth"
    const val feedbackLastSubmittedAt = "feedbackLastSubmittedAt"

    // Legacy single-provider keys retained strictly for one-time migration & test parity
    const val savedAccounts = "saved_accounts"
    const val username = "df_username"
    const val password = "df_password"
    const val cookie = "df_cookie"
    const val dfNickname = "df_nickname"

    fun ensureDefaultBooleans(prefs: SharedPreferences) {
        if (!prefs.contains(useDFNickname)) {
            prefs.edit().putBoolean(useDFNickname, true).apply()
        }
    }

    /** An old explicit opt-out is valid. The legacy default of true cannot grant consent. */
    fun anonymousTelemetryChoice(prefs: SharedPreferences): Boolean? = try {
        when {
            prefs.contains(anonymousTelemetryOptIn) -> prefs.getBoolean(anonymousTelemetryOptIn, false)
            !prefs.getBoolean(legacyTelemetry, true) -> false
            else -> null
        }
    } catch (_: ClassCastException) {
        null
    }

    fun isAnonymousTelemetryEnabled(prefs: SharedPreferences): Boolean =
        anonymousTelemetryChoice(prefs) == true

    /**
     * Search and alias capabilities are always on; drop the values that older
     * versions persisted for their removed toggles.
     */
    fun removeRetiredKeys(prefs: SharedPreferences) {
        val retired = listOf("enable_show_alias", "enable_alias_search", "enable_charter_search")
            .filter { prefs.contains(it) }
        if (retired.isEmpty()) return
        prefs.edit().apply { retired.forEach { remove(it) } }.apply()
    }
}
