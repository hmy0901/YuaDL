package com.hmy0901.yuadl.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hmy0901.yuadl.core.downloader.FilenameFormatter
import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.SlideshowAutoAspectStrategy
import com.hmy0901.yuadl.core.model.SlideshowCanvasFitMode
import com.hmy0901.yuadl.core.model.UpdateChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "yuadl_settings")

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

enum class AppLanguage(val tag: String) {
    SYSTEM(""),
    TRADITIONAL_CHINESE("zh-TW"),
    SIMPLIFIED_CHINESE("zh-CN"),
    ENGLISH("en");

    companion object {
        fun fromLanguageTag(rawTag: String?): AppLanguage {
            val t = rawTag?.trim().orEmpty()
            if (t.isEmpty()) return SYSTEM
            val lower = t.lowercase()
            return when {
                lower.startsWith("zh-tw") || lower.startsWith("zh-hk") || lower.startsWith("zh-mo") || lower.contains("hant") ->
                    TRADITIONAL_CHINESE
                lower.startsWith("zh-cn") || lower.startsWith("zh-sg") || lower.contains("hans") || lower == "zh" ->
                    SIMPLIFIED_CHINESE
                lower.startsWith("en") -> ENGLISH
                else -> SYSTEM
            }
        }
    }
}

enum class StorageLocationMode {
    MEDIA_STORE,
    SAF_CUSTOM
}

data class AppSettings(
    val selectionStrategy: SelectionStrategy = SelectionStrategy.HIGHEST_OVERALL,
    val qualityPreference: QualityPreference = QualityPreference.BEST,
    val codecPreference: CodecPreference = CodecPreference.AUTO_BEST,
    val storageMode: StorageLocationMode = StorageLocationMode.MEDIA_STORE,
    val safTreeUri: String? = null,
    val filenameTemplate: String = FilenameFormatter.DEFAULT_TEMPLATE,
    val maxConcurrentDownloads: Int = 4,
    val enableSegmentedDownload: Boolean = true,
    val motionDownloadMode: MotionDownloadMode = MotionDownloadMode.COMPLETE_MOTION_PHOTO,
    val motionPhotoOutputMode: MotionPhotoOutputMode = MotionPhotoOutputMode.PAIRED_STILL_AND_VIDEO,
    val preferredSlideshowFitMode: SlideshowCanvasFitMode? = null,
    val preferredAutoAspectStrategy: SlideshowAutoAspectStrategy? = null,
    val wifiOnlyDownloads: Boolean = false,
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val updateChannel: UpdateChannel = UpdateChannel.BETA,
    val autoCheckUpdates: Boolean = true,
    val lastUpdateCheckEpochMs: Long = 0L
) {
    /**
     * Resolves the effective slideshow fit mode: defaults to PRESERVE_QUALITY_UNIFIED_DISPLAY
     * when unset, while strictly honoring any previously saved user choice on upgrade.
     */
    val effectiveSlideshowFitMode: SlideshowCanvasFitMode
        get() = preferredSlideshowFitMode ?: SlideshowCanvasFitMode.PRESERVE_QUALITY_UNIFIED_DISPLAY

    val effectiveAutoAspectStrategy: SlideshowAutoAspectStrategy
        get() = preferredAutoAspectStrategy ?: SlideshowAutoAspectStrategy.SMART_DOMINANT_RATIO
}

class SettingsRepository(private val context: Context) {
    private object Keys {
        val STRATEGY = stringPreferencesKey("selection_strategy")
        val QUALITY = stringPreferencesKey("quality_pref")
        val CODEC = stringPreferencesKey("codec_pref")
        val STORAGE_MODE = stringPreferencesKey("storage_mode")
        val SAF_URI = stringPreferencesKey("saf_tree_uri")
        val FILENAME_TEMPLATE = stringPreferencesKey("filename_template")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val ENABLE_SEGMENTED = booleanPreferencesKey("enable_segmented_download")
        val MOTION_DOWNLOAD_MODE = stringPreferencesKey("motion_download_mode")
        val MOTION_OUTPUT_MODE = stringPreferencesKey("motion_output_mode")
        val SLIDESHOW_FIT_MODE = stringPreferencesKey("slideshow_fit_mode")
        val SLIDESHOW_AUTO_ASPECT_STRATEGY = stringPreferencesKey("slideshow_auto_aspect_strategy")
        val WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val LANGUAGE = stringPreferencesKey("app_language")
        val THEME = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val UPDATE_CHANNEL = stringPreferencesKey("update_channel")
        val AUTO_UPDATE = booleanPreferencesKey("auto_check_updates")
        val LAST_UPDATE_CHECK = longPreferencesKey("last_update_check_epoch_ms")
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { p ->
        val savedFitMode = p[Keys.SLIDESHOW_FIT_MODE]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { SlideshowCanvasFitMode.valueOf(raw) }.getOrNull()
        }
        val savedAutoStrategy = p[Keys.SLIDESHOW_AUTO_ASPECT_STRATEGY]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { SlideshowAutoAspectStrategy.valueOf(raw) }.getOrNull()
        }
        AppSettings(
            selectionStrategy = enumOrDefault(p[Keys.STRATEGY], SelectionStrategy.HIGHEST_OVERALL),
            qualityPreference = enumOrDefault(p[Keys.QUALITY], QualityPreference.BEST),
            codecPreference = enumOrDefault(p[Keys.CODEC], CodecPreference.AUTO_BEST),
            storageMode = enumOrDefault(p[Keys.STORAGE_MODE], StorageLocationMode.MEDIA_STORE),
            safTreeUri = p[Keys.SAF_URI],
            filenameTemplate = p[Keys.FILENAME_TEMPLATE]?.takeIf { it.isNotBlank() } ?: FilenameFormatter.DEFAULT_TEMPLATE,
            maxConcurrentDownloads = (p[Keys.MAX_CONCURRENT] ?: 4).coerceIn(1, 8),
            enableSegmentedDownload = p[Keys.ENABLE_SEGMENTED] ?: true,
            motionDownloadMode = enumOrDefault(p[Keys.MOTION_DOWNLOAD_MODE], MotionDownloadMode.COMPLETE_MOTION_PHOTO),
            motionPhotoOutputMode = enumOrDefault(p[Keys.MOTION_OUTPUT_MODE], MotionPhotoOutputMode.PAIRED_STILL_AND_VIDEO),
            preferredSlideshowFitMode = savedFitMode,
            preferredAutoAspectStrategy = savedAutoStrategy,
            wifiOnlyDownloads = p[Keys.WIFI_ONLY] ?: false,
            appLanguage = enumOrDefault(p[Keys.LANGUAGE], AppLanguage.SYSTEM),
            themeMode = enumOrDefault(p[Keys.THEME], ThemeMode.SYSTEM),
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: true,
            updateChannel = enumOrDefault(p[Keys.UPDATE_CHANNEL], UpdateChannel.BETA),
            autoCheckUpdates = p[Keys.AUTO_UPDATE] ?: true,
            lastUpdateCheckEpochMs = p[Keys.LAST_UPDATE_CHECK] ?: 0L
        )
    }

    suspend fun setSelectionStrategy(strategy: SelectionStrategy) {
        context.dataStore.edit { it[Keys.STRATEGY] = strategy.name }
    }

    suspend fun setQualityPreference(pref: QualityPreference) {
        context.dataStore.edit { it[Keys.QUALITY] = pref.name }
    }

    suspend fun setCodecPreference(pref: CodecPreference) {
        context.dataStore.edit { it[Keys.CODEC] = pref.name }
    }

    suspend fun setStorageMediaStore() {
        context.dataStore.edit {
            it[Keys.STORAGE_MODE] = StorageLocationMode.MEDIA_STORE.name
        }
    }

    suspend fun setStorageSafUri(uriString: String) {
        context.dataStore.edit {
            it[Keys.STORAGE_MODE] = StorageLocationMode.SAF_CUSTOM.name
            it[Keys.SAF_URI] = uriString
        }
    }

    suspend fun setFilenameTemplate(template: String) {
        context.dataStore.edit {
            it[Keys.FILENAME_TEMPLATE] = template.trim().ifBlank { FilenameFormatter.DEFAULT_TEMPLATE }
        }
    }

    suspend fun setMaxConcurrentDownloads(count: Int) {
        context.dataStore.edit { it[Keys.MAX_CONCURRENT] = count.coerceIn(1, 8) }
    }

    suspend fun setEnableSegmentedDownload(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_SEGMENTED] = enabled }
    }

    suspend fun setMotionDownloadMode(mode: MotionDownloadMode) {
        context.dataStore.edit { it[Keys.MOTION_DOWNLOAD_MODE] = mode.name }
    }

    suspend fun setMotionPhotoOutputMode(mode: MotionPhotoOutputMode) {
        context.dataStore.edit { it[Keys.MOTION_OUTPUT_MODE] = mode.name }
    }

    suspend fun setPreferredSlideshowFitMode(mode: SlideshowCanvasFitMode) {
        context.dataStore.edit { it[Keys.SLIDESHOW_FIT_MODE] = mode.name }
    }

    suspend fun setPreferredAutoAspectStrategy(strategy: SlideshowAutoAspectStrategy) {
        context.dataStore.edit { it[Keys.SLIDESHOW_AUTO_ASPECT_STRATEGY] = strategy.name }
    }

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WIFI_ONLY] = enabled }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.dataStore.edit { it[Keys.LANGUAGE] = language.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setUpdateChannel(channel: UpdateChannel) {
        context.dataStore.edit { it[Keys.UPDATE_CHANNEL] = channel.name }
    }

    suspend fun setAutoCheckUpdates(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_UPDATE] = enabled }
    }

    suspend fun setLastUpdateCheckEpochMs(epochMs: Long) {
        context.dataStore.edit { it[Keys.LAST_UPDATE_CHECK] = epochMs }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }
}
