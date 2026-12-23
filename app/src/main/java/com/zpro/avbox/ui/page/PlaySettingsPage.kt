package com.zpro.avbox.ui.page

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.offline.OfflineNotice
import com.zpro.avbox.player.BasePlayerView
import com.zpro.avbox.player.PlaybackService
import com.zpro.avbox.player.controller.PlayerTextFormat
import com.zpro.avbox.player.effect.anime4k.Anime4kTier
import com.zpro.avbox.player.state.PlaybackSettingsState
import com.zpro.avbox.player.thirdparty.PlayerCatalog
import com.zpro.avbox.ui.components.AVBoxAlertDialog
import com.zpro.avbox.ui.components.AVBoxDialogButton
import com.zpro.avbox.ui.components.AppTopBarScaffold
import com.zpro.avbox.ui.components.LocalSheetDismiss
import com.zpro.avbox.ui.components.LocalSheetDismissThen
import com.zpro.avbox.ui.components.SettingsCard
import com.zpro.avbox.ui.components.SettingsCardPosition
import com.zpro.avbox.ui.components.SettingsGroup
import com.zpro.avbox.ui.components.SettingsOptionMenuRow
import com.zpro.avbox.ui.components.SettingsSliderRow
import com.zpro.avbox.ui.components.SettingsSwitchRow
import com.zpro.avbox.ui.components.TopBarActionBox
import com.zpro.avbox.ui.settings.UiSettingsState
import kotlin.math.roundToInt

private const val DecodeHard = "硬解码" // i18n: keep
private const val DecodeSoft = "软解码" // i18n: keep

/** 与播放器参数面板一致的倍速档位（PlayerConfigDelegate.speedOptions）。 */
private val DefaultSpeedOptions = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 3.0f)

@Composable
fun PlaySettingsScreen(onNavigateBack: () -> Unit) {
    val config = PlaybackSettingsState.config
    val context = LocalContext.current
    var showPrewarmWarning by remember { mutableStateOf(false) }
    var sliderPreloadDuration by remember(config.preloadDuration) { mutableStateOf(config.preloadDuration) }
    var sliderCacheSize by remember(config.exoCacheSizeMb) { mutableStateOf(config.exoCacheSizeMb) }
    var offlineWifiOnly by remember { mutableStateOf(OfflineNotice.wifiOnly()) }

    val listState = rememberScrollState()
    AppTopBarScaffold(
        titleContent = {
            Text(
                text = stringResource(R.string.settings_play),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        navigationIcon = {
            TopBarActionBox(R.drawable.ic_arrow_left, stringResource(R.string.common_back), onClick = onNavigateBack)
        },
    ) { topPad, _ ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(listState)
                .padding(horizontal = 16.dp)
                .padding(bottom = 8.dp),
        ) {
            Spacer(Modifier.height(topPad + 8.dp))

            val playerTypes = PlayerCatalog.all().sortedDescending()
            val currentPlayType = if (playerTypes.contains(config.playType)) config.playType else 2
            SettingsGroup(title = stringResource(R.string.settings_group_play_picture)) {
                SettingsCard(SettingsCardPosition.FIRST) {
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_play_kernel),
                        leadingIconRes = R.drawable.ic_play_kernel,
                        valueText = PlayerCatalog.name(currentPlayType),
                        options = playerTypes.map { PlayerCatalog.name(it) },
                        selectedIndex = playerTypes.indexOf(currentPlayType).coerceAtLeast(0),
                        onSelect = { idx -> PlaybackSettingsState.playType = playerTypes[idx] },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_play_render),
                        leadingIconRes = R.drawable.ic_play_render,
                        valueText = PlayerTextFormat.renderName(config.playRender),
                        options = listOf("SurfaceView", "TextureView"),
                        selectedIndex = 1 - config.playRender,
                        onSelect = { idx ->
                            val render = 1 - idx
                            if (render == 0 && config.playTunnel) PlaybackSettingsState.playTunnel = false
                            PlaybackSettingsState.playRender = render
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    val scales = listOf(
                        BasePlayerView.SCREEN_SCALE_DEFAULT to stringResource(R.string.common_default),
                        BasePlayerView.SCREEN_SCALE_16_9 to "16:9",
                        BasePlayerView.SCREEN_SCALE_4_3 to "4:3",
                        BasePlayerView.SCREEN_SCALE_MATCH_PARENT to stringResource(R.string.player_scale_fill),
                        BasePlayerView.SCREEN_SCALE_ORIGINAL to stringResource(R.string.player_scale_origin),
                        BasePlayerView.SCREEN_SCALE_CENTER_CROP to stringResource(R.string.player_scale_crop),
                    )
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_play_scale),
                        leadingIconRes = R.drawable.ic_play_scale,
                        valueText = PlayerTextFormat.scaleName(config.playScale),
                        options = scales.map { it.second },
                        selectedIndex = scales.indexOfFirst { it.first == config.playScale },
                        onSelect = { idx -> PlaybackSettingsState.playScale = scales[idx].first },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    val codec = config.exoDecode
                    val decodeLabels = listOf(
                        stringResource(R.string.player_decode_hard),
                        stringResource(R.string.player_decode_soft),
                    )
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_play_decode),
                        leadingIconRes = R.drawable.ic_play_decode,
                        valueText = when (codec) {
                            DecodeSoft -> decodeLabels[1]
                            DecodeHard -> decodeLabels[0]
                            else -> codec
                        },
                        enabled = currentPlayType == 2,
                        options = decodeLabels,
                        selectedIndex = if (codec == DecodeSoft) 1 else 0,
                        onSelect = { idx -> PlaybackSettingsState.exoDecode = if (idx == 1) DecodeSoft else DecodeHard },
                    )
                }
                SettingsCard(SettingsCardPosition.LAST) {
                    val tiers = Anime4kTier.entries
                    val labels = tiers.map { stringResource(it.labelRes) }
                    val selected = tiers.indexOfFirst { it.name == config.anime4kTier }.coerceAtLeast(0)
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_play_anime4k),
                        leadingIconRes = R.drawable.ic_play_anime4k,
                        valueText = labels[selected],
                        enabled = currentPlayType == 2,
                        options = labels,
                        selectedIndex = selected,
                        onSelect = { idx -> PlaybackSettingsState.anime4kTier = tiers[idx].name },
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            SettingsGroup(title = stringResource(R.string.settings_group_play_behavior)) {
                SettingsCard(SettingsCardPosition.FIRST) {
                    val speedLabels = DefaultSpeedOptions.map { "${it}x" }
                    val selected = DefaultSpeedOptions.indexOfFirst { it == config.defaultSpeed }
                        .takeIf { it >= 0 } ?: 1
                    SettingsOptionMenuRow(
                        title = stringResource(R.string.settings_default_speed),
                        leadingIconRes = R.drawable.ic_pref_long_press_speed,
                        subtitle = stringResource(R.string.settings_default_speed_subtitle),
                        valueText = speedLabels[selected],
                        options = speedLabels,
                        selectedIndex = selected,
                        onSelect = { idx -> PlaybackSettingsState.defaultSpeed = DefaultSpeedOptions[idx] },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_play_kernel_prewarm),
                        leadingIconRes = R.drawable.ic_play_prewarm,
                        subtitle = stringResource(R.string.settings_play_kernel_prewarm_subtitle),
                        checked = config.kernelPrewarm,
                        onCheckedChange = { checked ->
                            if (checked) {
                                showPrewarmWarning = true
                            } else {
                                PlaybackSettingsState.kernelPrewarm = false
                                PlaybackService.onPrewarmPreferenceChanged(context, false)
                            }
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_play_tunnel),
                        leadingIconRes = R.drawable.ic_play_tunnel,
                        checked = config.playTunnel,
                        onCheckedChange = { checked ->
                            if (checked && config.playRender != 1) PlaybackSettingsState.playRender = 1
                            PlaybackSettingsState.playTunnel = checked
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_play_prefer_aac),
                        leadingIconRes = R.drawable.ic_play_aac,
                        checked = config.preferAac,
                        onCheckedChange = { PlaybackSettingsState.preferAac = it },
                    )
                }
                SettingsCard(SettingsCardPosition.LAST) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.settings_music_page),
                        leadingIconRes = R.drawable.ic_music_page,
                        subtitle = stringResource(R.string.settings_music_page_subtitle),
                        checked = UiSettingsState.config.musicAutoOpenPage,
                        onCheckedChange = { UiSettingsState.musicAutoOpenPage = it },
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            SettingsGroup(title = stringResource(R.string.settings_group_preload_cache)) {
                SettingsCard(SettingsCardPosition.FIRST) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.preload_next_episode),
                        leadingIconRes = R.drawable.ic_preload_next,
                        subtitle = stringResource(R.string.preload_next_episode_subtitle),
                        checked = config.preloadNextEpisode,
                        onCheckedChange = { PlaybackSettingsState.preloadNextEpisode = it },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSliderRow(
                        title = stringResource(R.string.preload_duration),
                        leadingIconRes = R.drawable.ic_preload_duration,
                        value = sliderPreloadDuration.toFloat(),
                        valueText = "${sliderPreloadDuration}s",
                        valueRange = 20f..120f,
                        steps = 9,
                        onValueChange = { sliderPreloadDuration = ((it - 20) / 10).roundToInt() * 10 + 20 },
                        onValueChangeFinished = {
                            if (sliderPreloadDuration != config.preloadDuration) {
                                PlaybackSettingsState.preloadDuration = sliderPreloadDuration
                            }
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.preload_play_cache),
                        leadingIconRes = R.drawable.ic_play_cache,
                        subtitle = stringResource(R.string.preload_play_cache_subtitle),
                        checked = config.playCache,
                        onCheckedChange = { PlaybackSettingsState.playCache = it },
                    )
                }
                SettingsCard(SettingsCardPosition.MIDDLE) {
                    SettingsSliderRow(
                        title = stringResource(R.string.preload_cache_size),
                        leadingIconRes = R.drawable.ic_cache_size,
                        value = sliderCacheSize.toFloat(),
                        valueText = if (sliderCacheSize >= 1024) "%.1fGB".format(sliderCacheSize / 1024f) else "${sliderCacheSize}MB",
                        valueRange = 128f..4096f,
                        steps = 30,
                        onValueChange = { sliderCacheSize = ((it - 128) / 128).roundToInt() * 128 + 128 },
                        onValueChangeFinished = {
                            if (sliderCacheSize != config.exoCacheSizeMb) {
                                PlaybackSettingsState.exoCacheSizeMb = sliderCacheSize
                            }
                        },
                    )
                }
                SettingsCard(SettingsCardPosition.LAST) {
                    SettingsSwitchRow(
                        title = stringResource(R.string.offline_wifi_only),
                        leadingIconRes = R.drawable.ic_tab_offline,
                        subtitle = stringResource(R.string.offline_wifi_only_subtitle),
                        checked = offlineWifiOnly,
                        onCheckedChange = {
                            offlineWifiOnly = it
                            OfflineNotice.setWifiOnly(it)
                        },
                    )
                }
            }

            Spacer(Modifier.height(64.dp))
        }
    }

    if (showPrewarmWarning) {
        AVBoxAlertDialog(
            onDismissRequest = { showPrewarmWarning = false },
            title = { Text(stringResource(R.string.dialog_kernel_prewarm_title)) },
            text = { Text(stringResource(R.string.dialog_kernel_prewarm_message)) },
            dismissButton = {
                val dismiss = LocalSheetDismiss.current
                AVBoxDialogButton(
                    text = stringResource(R.string.dialog_kernel_prewarm_cancel),
                    onClick = { dismiss() },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                val dismissThen = LocalSheetDismissThen.current
                AVBoxDialogButton(
                    text = stringResource(R.string.dialog_kernel_prewarm_confirm),
                    onClick = {
                        dismissThen {
                            PlaybackSettingsState.kernelPrewarm = true
                            PlaybackService.onPrewarmPreferenceChanged(context, true)
                            showPrewarmWarning = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    emphasized = true,
                )
            },
        )
    }
}
