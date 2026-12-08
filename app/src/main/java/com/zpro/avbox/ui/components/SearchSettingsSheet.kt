package com.zpro.avbox.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zpro.avbox.R
import com.zpro.avbox.bean.SourceBean
import com.zpro.avbox.util.HomeSettings

@Composable
fun SearchSettingsSheet(
    sources: List<SourceBean>,
    selected: Set<String>,
    onApplySelection: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val allKeys = remember(sources) { sources.map { it.key.orEmpty() }.toSet() }
    val homeLayout by HomeSettings.layoutFlow.collectAsStateWithLifecycle()

    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.7f).dp

    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.home_site_settings_title),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.heightIn(max = maxSheetHeight),
        cancelEnabled = false,
        confirmEnabled = false,
        headerContent = {
            Text(
                text = stringResource(R.string.search_home_poster),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp),
            )
            CapsuleSegmentedButton(
                options = listOf(
                    SegmentOption(
                        label = stringResource(R.string.search_layout_horizontal),
                        value = HomeSettings.HomeLayout.Horizontal,
                    ),
                    SegmentOption(
                        label = stringResource(R.string.search_layout_vertical),
                        value = HomeSettings.HomeLayout.Vertical,
                    ),
                ),
                selectedValue = homeLayout,
                onOptionSelected = { HomeSettings.layout = it },
                style = SegmentStyle.Separated,
                containerColor = MaterialTheme.colorScheme.surfaceBright,
                pressMorph = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.search_sites),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = if (selected.isEmpty()) {
                            stringResource(R.string.search_sites_none_hint)
                        } else {
                            stringResource(R.string.search_sites_selected_hint, selected.size, allKeys.size)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onApplySelection(allKeys) }) { Text(stringResource(R.string.common_select_all)) }
                TextButton(onClick = { onApplySelection(allKeys - selected) }) { Text(stringResource(R.string.common_invert_selection)) }
            }
            if (sources.isEmpty()) {
                Text(
                    text = stringResource(R.string.search_sites_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp)) {
                    // 与订阅源弹窗同一套选择卡：SettingsCard + SettingsOptionRow。
                    SettingsGroup(title = null) {
                        sources.forEachIndexed { index, source ->
                            val key = source.key.orEmpty()
                            SettingsCard(
                                position = when {
                                    sources.size == 1 -> SettingsCardPosition.SINGLE
                                    index == 0 -> SettingsCardPosition.FIRST
                                    index == sources.lastIndex -> SettingsCardPosition.LAST
                                    else -> SettingsCardPosition.MIDDLE
                                },
                                color = MaterialTheme.colorScheme.surfaceBright,
                            ) {
                                SettingsOptionRow(
                                    title = source.name?.takeIf { it.isNotEmpty() } ?: key,
                                    selected = key in selected,
                                    onClick = {
                                        onApplySelection(
                                            if (key in selected) selected - key else selected + key,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
