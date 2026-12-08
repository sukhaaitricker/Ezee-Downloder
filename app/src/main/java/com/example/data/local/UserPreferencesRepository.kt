package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.DefaultQualityPreset
import com.example.ui.theme.AppThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.ezeeDataStore: DataStore<Preferences> by preferencesDataStore(name = "ezee_preferences")

data class UserPreferences(
    val defaultQuality: DefaultQualityPreset = DefaultQualityPreset.HD_1080,
    val wifiOnlyDownloads: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val customExtractorBaseUrl: String = "",
    val customExtractorApiKey: String = "",
    val showAdSlotPreviews: Boolean = true,
    val adMobBannerUnitId: String = "",
    val adMobRewardedUnitId: String = "",
    val proPreviewActive: Boolean = false,
    val savedWhatsAppTreeUri: String = ""
)

class UserPreferencesRepository(private val context: Context) {
    private object Keys {
        val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val EXTRACTOR_URL = stringPreferencesKey("extractor_base_url")
        val EXTRACTOR_API_KEY = stringPreferencesKey("extractor_api_key")
        val SHOW_AD_PREVIEWS = booleanPreferencesKey("show_ad_slot_previews")
        val ADMOB_BANNER_ID = stringPreferencesKey("admob_banner_unit_id")
        val ADMOB_REWARDED_ID = stringPreferencesKey("admob_rewarded_unit_id")
        val PRO_PREVIEW_ACTIVE = booleanPreferencesKey("pro_preview_active")
        val WHATSAPP_TREE_URI = stringPreferencesKey("whatsapp_tree_uri")
    }

    val preferencesFlow: Flow<UserPreferences> = context.ezeeDataStore.data.map { prefs ->
        UserPreferences(
            defaultQuality = DefaultQualityPreset.safeValueOf(prefs[Keys.DEFAULT_QUALITY]),
            wifiOnlyDownloads = prefs[Keys.WIFI_ONLY] ?: false,
            themeMode = AppThemeMode.entries.firstOrNull { it.name == prefs[Keys.THEME_MODE] }
                ?: AppThemeMode.SYSTEM,
            customExtractorBaseUrl = prefs[Keys.EXTRACTOR_URL] ?: "",
            customExtractorApiKey = prefs[Keys.EXTRACTOR_API_KEY] ?: "",
            showAdSlotPreviews = prefs[Keys.SHOW_AD_PREVIEWS] ?: true,
            adMobBannerUnitId = prefs[Keys.ADMOB_BANNER_ID] ?: "",
            adMobRewardedUnitId = prefs[Keys.ADMOB_REWARDED_ID] ?: "",
            proPreviewActive = prefs[Keys.PRO_PREVIEW_ACTIVE] ?: false,
            savedWhatsAppTreeUri = prefs[Keys.WHATSAPP_TREE_URI] ?: ""
        )
    }

    suspend fun setDefaultQuality(preset: DefaultQualityPreset) {
        context.ezeeDataStore.edit { it[Keys.DEFAULT_QUALITY] = preset.name }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.ezeeDataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.ezeeDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun saveExtractorConfig(baseUrl: String, apiKey: String) {
        context.ezeeDataStore.edit {
            it[Keys.EXTRACTOR_URL] = baseUrl.trim()
            it[Keys.EXTRACTOR_API_KEY] = apiKey.trim()
        }
    }

    suspend fun saveMonetizationConfig(
        showAdSlotPreviews: Boolean,
        bannerUnitId: String,
        rewardedUnitId: String,
        proPreviewActive: Boolean
    ) {
        context.ezeeDataStore.edit {
            it[Keys.SHOW_AD_PREVIEWS] = showAdSlotPreviews
            it[Keys.ADMOB_BANNER_ID] = bannerUnitId.trim()
            it[Keys.ADMOB_REWARDED_ID] = rewardedUnitId.trim()
            it[Keys.PRO_PREVIEW_ACTIVE] = proPreviewActive
        }
    }

    suspend fun setProPreviewActive(active: Boolean) {
        context.ezeeDataStore.edit { it[Keys.PRO_PREVIEW_ACTIVE] = active }
    }

    suspend fun saveWhatsAppTreeUri(uriString: String) {
        context.ezeeDataStore.edit { it[Keys.WHATSAPP_TREE_URI] = uriString }
    }
}
