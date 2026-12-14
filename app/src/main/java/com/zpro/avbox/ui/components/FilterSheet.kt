package com.zpro.avbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.bean.MovieSort
import com.zpro.avbox.ui.theme.ChipNoBorder
import com.zpro.avbox.ui.theme.filterChipColorsOnWhite

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(
    sort: MovieSort.SortData,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, String>) -> Unit,
) {
    var selection by remember(sort.id) { mutableStateOf(sort.filterSelect.toMap()) }
    val applyFilter: (Map<String, String>) -> Unit = onConfirm
    // 左侧按钮语义随选中状态切换：
    // 有选中 → 「清除」（清空并生效）；没选中 → 「取消」（只关闭，不触发一次空筛选请求）。
    val hasSelection = selection.isNotEmpty()
    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.filter_title, sort.name ?: ""),
        // 「清除」复用标题行左侧（原取消位）而不是内容区底部：
        // 底部再摆一个清除按钮，用户会以为要「先清除、再确认」两步走；
        // 挪到取消位后一按即清空并关闭，与其它弹窗的左侧按钮位置一致。
        // 放弃修改直接退出由遮罩 / 返回键承担（弹窗本身支持点击外部关闭）。
        cancelText = stringResource(
            if (hasSelection) R.string.filter_clear else R.string.common_cancel,
        ),
        confirmText = stringResource(R.string.common_confirm),
        // 取消时不应用任何筛选：没选中本来就等于默认列表，再发一次请求只是白刷新。
        onCancel = { if (hasSelection) applyFilter(emptyMap()) },
        onConfirm = { applyFilter(selection) },
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            // FilterChip 默认被撑到 48dp 触摸热区（可见只有 32dp），换行时每行上下各多出 8dp，
            // 视觉行距会比设定的 spacing 大一倍。关掉热区补偿后行距才与列距一致
            // （与下载面板 / 选集面板同一处理）。
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                sort.filters.forEachIndexed { index, filter ->
                    Text(
                        text = filter.name ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        // 标题行已经给出下边距，第一组筛选条件不再自带顶部留白
                        modifier = Modifier.padding(top = if (index == 0) 0.dp else 8.dp, bottom = 8.dp),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        // 行间距与列间距一致：换行后上下两排的间隔要和左右相邻两颗一样，
                        // 不然多行时观感会"挤成一片"。
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        filter.values.orEmpty().forEach { (valueKey, valueName) ->
                            FilterChip(
                                selected = selection[filter.key.orEmpty()] == valueKey,
                                onClick = {
                                    selection = if (selection[filter.key.orEmpty()] == valueKey) {
                                        selection - filter.key.orEmpty()
                                    } else {
                                        selection + (filter.key.orEmpty() to valueKey)
                                    }
                                },
                                label = { Text(valueName) },
                                shape = RoundedCornerShape(18.dp),
                                colors = MaterialTheme.colorScheme.filterChipColorsOnWhite(),
                                border = ChipNoBorder,
                            )
                        }
                    }
                }
            }
            // 面板自身不垫导航栏安全区，内容会直接贴到屏幕底边。
            // 与下载面板 / 选集面板同一口径：导航栏高度 + 16dp 固定留白。
            Spacer(
                modifier = Modifier.height(
                    WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues()
                        .calculateBottomPadding() + 16.dp,
                ),
            )
        }
    }
}
