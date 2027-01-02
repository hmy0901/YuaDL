package com.hmy0901.yuadl.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hmy0901.yuadl.BuildConfig
import com.hmy0901.yuadl.R
import com.hmy0901.yuadl.core.model.CodecPreference
import com.hmy0901.yuadl.core.model.MotionDownloadMode
import com.hmy0901.yuadl.core.model.MotionPhotoOutputMode
import com.hmy0901.yuadl.core.model.Platform
import com.hmy0901.yuadl.core.model.QualityPreference
import com.hmy0901.yuadl.core.model.SelectionStrategy
import com.hmy0901.yuadl.core.model.UpdateChannel
import com.hmy0901.yuadl.core.updater.ReleaseUpdateInfo
import com.hmy0901.yuadl.service.BackgroundSystemSnapshot
import com.hmy0901.yuadl.settings.AppLanguage
import com.hmy0901.yuadl.settings.AppSettings
import com.hmy0901.yuadl.settings.StorageLocationMode
import com.hmy0901.yuadl.settings.ThemeMode
import com.hmy0901.yuadl.ui.AccountStatusState
import com.hmy0901.yuadl.ui.UpdateUiState
import com.hmy0901.yuadl.ui.components.UiFormatters
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    accountStatus: AccountStatusState,
    updateState: UpdateUiState,
    stagingCacheBytes: Long,
    backgroundHealth: BackgroundSystemSnapshot? = null,
    onOpenBatterySettings: () -> Unit = {},
    onOpenAppDetailsSettings: () -> Unit = {},
    onSelectionStrategyChange: (SelectionStrategy) -> Unit,
    onQualityChange: (QualityPreference) -> Unit,
    onCodecChange: (CodecPreference) -> Unit,
    onSelectMediaStore: () -> Unit,
    onPickSafDirectory: () -> Unit,
    onFilenameTemplateChange: (String) -> Unit,
    onConcurrentChange: (Int) -> Unit,
    onSegmentedDownloadChange: (Boolean) -> Unit,
    onMotionDownloadModeChange: (MotionDownloadMode) -> Unit,
    onMotionOutputModeChange: (MotionPhotoOutputMode) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onClearStagingCache: () -> Unit,
    onSignInPlatform: (Platform) -> Unit,
    onSignOutPlatform: (Platform) -> Unit,
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onUpdateChannelChange: (UpdateChannel) -> Unit,
    onAutoCheckUpdateChange: (Boolean) -> Unit,
    onSaveGitHubPat: (String) -> Unit,
    onClearGitHubPat: () -> Unit,
    onCheckUpdatesNow: () -> Unit,
    onInstallUpdate: (ReleaseUpdateInfo) -> Unit,
    onDismissUpdateDialog: () -> Unit
) {
    var templateInput by remember(settings.filenameTemplate) { mutableStateOf(settings.filenameTemplate) }
    var showPatDialog by remember { mutableStateOf(false) }
    var patDraft by remember { mutableStateOf("") }
    var showAdvancedUpdates by remember { mutableStateOf(false) }
    var showClearStagingDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Quality & Codec
        item {
            SettingsCard(title = stringResource(R.string.settings_section_quality)) {
                Text(stringResource(R.string.settings_selection_strategy), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        SelectionStrategy.HIGHEST_OVERALL to R.string.strategy_overall,
                        SelectionStrategy.HIGHEST_VIDEO_BITRATE to R.string.strategy_video_bitrate,
                        SelectionStrategy.HIGHEST_COMPATIBILITY to R.string.strategy_compatibility
                    ).forEach { (strategy, resId) ->
                        FilterChip(
                            selected = settings.selectionStrategy == strategy,
                            onClick = { onSelectionStrategyChange(strategy) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.settings_default_quality), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val items = listOf(
                        QualityPreference.BEST to R.string.quality_best,
                        QualityPreference.UHD_4K to R.string.quality_4k,
                        QualityPreference.QHD_2K to R.string.quality_2k,
                        QualityPreference.FHD_1080P to R.string.quality_1080p,
                        QualityPreference.HD_720P to R.string.quality_720p,
                        QualityPreference.DATA_SAVER to R.string.quality_datasaver
                    )
                    items.forEach { (pref, resId) ->
                        FilterChip(
                            selected = settings.qualityPreference == pref,
                            onClick = { onQualityChange(pref) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.settings_codec_pref), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        CodecPreference.AUTO_BEST to R.string.codec_auto,
                        CodecPreference.PREFER_MODERN_HEVC_AV1 to R.string.codec_modern,
                        CodecPreference.PREFER_H264_COMPATIBLE to R.string.codec_h264
                    ).forEach { (pref, resId) ->
                        FilterChip(
                            selected = settings.codecPreference == pref,
                            onClick = { onCodecChange(pref) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
            }
        }

        // 2. Storage & Downloads
        item {
            SettingsCard(title = stringResource(R.string.settings_section_storage)) {
                Text(stringResource(R.string.settings_storage_location), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.storageMode == StorageLocationMode.MEDIA_STORE,
                        onClick = onSelectMediaStore,
                        label = { Text(stringResource(R.string.settings_storage_mediastore)) }
                    )
                    FilterChip(
                        selected = settings.storageMode == StorageLocationMode.SAF_CUSTOM,
                        onClick = onPickSafDirectory,
                        label = { Text(stringResource(R.string.settings_storage_saf)) }
                    )
                }
                if (settings.storageMode == StorageLocationMode.SAF_CUSTOM) {
                    OutlinedButton(onClick = onPickSafDirectory) {
                        Text(stringResource(R.string.settings_pick_saf))
                    }
                    if (!settings.safTreeUri.isNullOrBlank()) {
                        Text(
                            text = settings.safTreeUri,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.settings_filename_template), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = templateInput,
                        onValueChange = { templateInput = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    OutlinedButton(onClick = { onFilenameTemplateChange(templateInput) }) {
                        Text(stringResource(R.string.action_save))
                    }
                }
                Text(
                    text = "{platform} {author} {title} {id} {quality} {codec} {fps} {date}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Text(stringResource(R.string.settings_concurrent, settings.maxConcurrentDownloads), style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = settings.maxConcurrentDownloads.toFloat(),
                    onValueChange = { onConcurrentChange(it.roundToInt()) },
                    valueRange = 1f..8f,
                    steps = 6
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(stringResource(R.string.settings_segmented_download), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = stringResource(R.string.settings_segmented_download_desc),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = settings.enableSegmentedDownload, onCheckedChange = onSegmentedDownloadChange)
                }
                HorizontalDivider()
                Text(stringResource(R.string.motion_download_mode_label), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        MotionDownloadMode.COMPLETE_MOTION_PHOTO to R.string.motion_mode_complete,
                        MotionDownloadMode.STATIC_IMAGE_ONLY to R.string.motion_mode_static_only,
                        MotionDownloadMode.MOTION_VIDEO_ONLY to R.string.motion_mode_video_only,
                        MotionDownloadMode.ORIGINAL_ANIMATED_FILE to R.string.motion_mode_original_animated
                    ).forEach { (mode, resId) ->
                        FilterChip(
                            selected = settings.motionDownloadMode == mode,
                            onClick = { onMotionDownloadModeChange(mode) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
                Text(stringResource(R.string.motion_output_mode_label), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = settings.motionPhotoOutputMode == MotionPhotoOutputMode.PAIRED_STILL_AND_VIDEO,
                        onClick = { onMotionOutputModeChange(MotionPhotoOutputMode.PAIRED_STILL_AND_VIDEO) },
                        label = { Text(stringResource(R.string.motion_output_paired)) }
                    )
                    FilterChip(
                        selected = settings.motionPhotoOutputMode == MotionPhotoOutputMode.EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO,
                        onClick = { onMotionOutputModeChange(MotionPhotoOutputMode.EXPERIMENTAL_SINGLE_FILE_MOTION_PHOTO) },
                        label = { Text(stringResource(R.string.motion_output_single_experimental)) }
                    )
                }
                Text(
                    text = stringResource(R.string.motion_output_experimental_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.settings_wifi_only), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.wifiOnlyDownloads, onCheckedChange = onWifiOnlyChange)
                }
                HorizontalDivider()
                Text(stringResource(R.string.settings_staging_cache_title), style = MaterialTheme.typography.labelLarge)
                Text(
                    text = stringResource(
                        R.string.settings_staging_cache_desc,
                        UiFormatters.formatFileSize(stagingCacheBytes, "0 B")
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { showClearStagingDialog = true },
                    enabled = stagingCacheBytes > 0L
                ) {
                    Text(stringResource(R.string.action_clear_staging_cache))
                }
            }
        }

        // 2b. Optional Background / Screen-Off Download Stability Guidance
        item {
            SettingsCard(title = stringResource(R.string.settings_section_bg_stability)) {
                Text(
                    text = stringResource(R.string.settings_bg_stability_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (backgroundHealth != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (backgroundHealth.ignoringBatteryOptimizations) {
                                stringResource(R.string.settings_bg_battery_opt_unrestricted)
                            } else {
                                stringResource(R.string.settings_bg_battery_opt_managed)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (backgroundHealth.ignoringBatteryOptimizations) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (backgroundHealth.isBackgroundRestricted) {
                                stringResource(R.string.settings_bg_restricted_yes)
                            } else {
                                stringResource(R.string.settings_bg_restricted_no)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (backgroundHealth.isBackgroundRestricted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (backgroundHealth.notificationsEnabled) {
                                stringResource(R.string.settings_bg_notif_enabled)
                            } else {
                                stringResource(R.string.settings_bg_notif_disabled)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (backgroundHealth.notificationsEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                        )
                    }
                    if (backgroundHealth.isSamsungDevice) {
                        Text(
                            text = stringResource(R.string.settings_bg_samsung_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.settings_bg_battery_disclosure),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = onOpenBatterySettings) {
                        Text(stringResource(R.string.action_open_battery_settings))
                    }
                    TextButton(onClick = onOpenAppDetailsSettings) {
                        Text(stringResource(R.string.action_open_app_info))
                    }
                }
            }
        }

        // 3. Accounts (Keystore encrypted)
        item {
            SettingsCard(title = stringResource(R.string.settings_section_accounts)) {
                Text(
                    text = stringResource(R.string.settings_account_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AccountRow(
                    platformName = stringResource(R.string.platform_douyin),
                    signedIn = accountStatus.douyinSignedIn,
                    onSignIn = { onSignInPlatform(Platform.DOUYIN) },
                    onSignOut = { onSignOutPlatform(Platform.DOUYIN) }
                )
                HorizontalDivider()
                AccountRow(
                    platformName = stringResource(R.string.platform_weibo),
                    signedIn = accountStatus.weiboSignedIn,
                    onSignIn = { onSignInPlatform(Platform.WEIBO) },
                    onSignOut = { onSignOutPlatform(Platform.WEIBO) }
                )
            }
        }

        // 4. Language & Appearance
        item {
            SettingsCard(title = stringResource(R.string.settings_section_appearance)) {
                Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        AppLanguage.SYSTEM to R.string.lang_system,
                        AppLanguage.TRADITIONAL_CHINESE to R.string.lang_zh_tw,
                        AppLanguage.SIMPLIFIED_CHINESE to R.string.lang_zh_cn,
                        AppLanguage.ENGLISH to R.string.lang_en
                    ).forEach { (lang, resId) ->
                        FilterChip(
                            selected = settings.appLanguage == lang,
                            onClick = { onLanguageChange(lang) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
                HorizontalDivider()
                Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        ThemeMode.SYSTEM to R.string.theme_system,
                        ThemeMode.LIGHT to R.string.theme_light,
                        ThemeMode.DARK to R.string.theme_dark
                    ).forEach { (mode, resId) ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onThemeChange(mode) },
                            label = { Text(stringResource(resId)) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.settings_dynamic_color), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.dynamicColor, onCheckedChange = onDynamicColorChange)
                }
            }
        }

        // 5. App Updates
        item {
            SettingsCard(title = stringResource(R.string.settings_section_updates)) {
                Text(stringResource(R.string.settings_update_channel), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.updateChannel == UpdateChannel.STABLE,
                        onClick = { onUpdateChannelChange(UpdateChannel.STABLE) },
                        label = { Text(stringResource(R.string.channel_stable)) }
                    )
                    FilterChip(
                        selected = settings.updateChannel == UpdateChannel.BETA,
                        onClick = { onUpdateChannelChange(UpdateChannel.BETA) },
                        label = { Text(stringResource(R.string.channel_beta)) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.settings_auto_update), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = settings.autoCheckUpdates, onCheckedChange = onAutoCheckUpdateChange)
                }
                Button(
                    onClick = onCheckUpdatesNow,
                    enabled = updateState !is UpdateUiState.Checking && updateState !is UpdateUiState.Downloading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.action_check_update))
                }
                UpdateStatusBanner(
                    updateState = updateState,
                    onInstall = onInstallUpdate,
                    onRetry = onCheckUpdatesNow
                )
                HorizontalDivider()
                TextButton(onClick = { showAdvancedUpdates = !showAdvancedUpdates }) {
                    Text(stringResource(R.string.settings_advanced_update_options))
                }
                if (showAdvancedUpdates) {
                    Text(stringResource(R.string.settings_private_pat), style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = if (accountStatus.hasGitHubPat) stringResource(R.string.settings_pat_configured)
                        else stringResource(R.string.settings_pat_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.settings_private_pat_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            patDraft = ""
                            showPatDialog = true
                        }) {
                            Text(stringResource(R.string.action_save))
                        }
                        if (accountStatus.hasGitHubPat) {
                            TextButton(onClick = onClearGitHubPat) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }
                }
            }
        }

        // 6. About
        item {
            SettingsCard(title = stringResource(R.string.settings_section_about)) {
                Text(
                    stringResource(R.string.about_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    stringResource(R.string.about_package_id, BuildConfig.APPLICATION_ID),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    stringResource(R.string.about_license, BuildConfig.APP_LICENSE),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    stringResource(R.string.about_repository, "github.com/${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO}"),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }

    if (showClearStagingDialog) {
        AlertDialog(
            onDismissRequest = { showClearStagingDialog = false },
            title = { Text(stringResource(R.string.settings_staging_cache_title)) },
            text = { Text(stringResource(R.string.settings_staging_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    onClearStagingCache()
                    showClearStagingDialog = false
                }) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearStagingDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showPatDialog) {
        AlertDialog(
            onDismissRequest = { showPatDialog = false },
            title = { Text(stringResource(R.string.settings_private_pat)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_private_pat_hint), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = patDraft,
                        onValueChange = { patDraft = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("github_pat_...") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSaveGitHubPat(patDraft)
                    showPatDialog = false
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showPatDialog = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (updateState is UpdateUiState.Available) {
        val rel = updateState.release
        AlertDialog(
            onDismissRequest = onDismissUpdateDialog,
            title = { Text(stringResource(R.string.update_available_title, rel.tagName)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(rel.changelog.ifBlank { rel.title }, style = MaterialTheme.typography.bodySmall)
                    Text(
                        text = "${rel.apkAsset.name} · ${rel.apkAsset.size / (1024 * 1024)} MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onInstallUpdate(rel) }) {
                    Text(stringResource(R.string.action_download_install))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissUpdateDialog) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun AccountRow(
    platformName: String,
    signedIn: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(platformName, style = MaterialTheme.typography.titleSmall)
            Text(
                text = if (signedIn) stringResource(R.string.settings_account_signed_in)
                else stringResource(R.string.settings_account_guest),
                style = MaterialTheme.typography.bodySmall,
                color = if (signedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        if (signedIn) {
            OutlinedButton(onClick = onSignOut) { Text(stringResource(R.string.action_sign_out)) }
        } else {
            Button(onClick = onSignIn) { Text(stringResource(R.string.action_sign_in)) }
        }
    }
}

@Composable
private fun UpdateStatusBanner(
    updateState: UpdateUiState,
    onInstall: (ReleaseUpdateInfo) -> Unit,
    onRetry: () -> Unit
) {
    when (updateState) {
        UpdateUiState.Idle -> Unit
        UpdateUiState.Checking -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.update_checking), style = MaterialTheme.typography.bodySmall)
        }
        is UpdateUiState.Available -> {
            OutlinedButton(onClick = { onInstall(updateState.release) }, modifier = Modifier.fillMaxWidth()) {
                Text("${stringResource(R.string.action_download_install)} (${updateState.release.tagName})")
            }
        }
        is UpdateUiState.Downloading -> {
            val pct = if (updateState.totalBytes > 0) (updateState.downloadedBytes.toFloat() / updateState.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { pct }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.update_downloading), style = MaterialTheme.typography.bodySmall)
        }
        is UpdateUiState.Verifying -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.update_verifying_signature), style = MaterialTheme.typography.bodySmall)
        }
        is UpdateUiState.ReadyForInstaller -> {
            Text(stringResource(R.string.update_installer_launched), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        is UpdateUiState.UpToDate -> {
            Text(
                text = if (updateState.waitingForNewerStable) stringResource(R.string.update_waiting_stable)
                else stringResource(R.string.update_up_to_date, updateState.currentVersion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        is UpdateUiState.AuthRequired -> {
            Text(updateState.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        is UpdateUiState.Error -> {
            Text(updateState.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.action_retry))
            }
        }
    }
}
