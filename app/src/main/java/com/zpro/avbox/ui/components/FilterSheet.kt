package com.zpro.avbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.bean.MovieSort
import com.zpro.avbox.ui.theme.filterChipColors

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FilterSheet(
    sort: MovieSort.SortData,
    onDismiss: () -> Unit,
    onConfirm: (Map<String, String>) -> Unit,
) {
    var selection by remember(sort.id) { mutableStateOf(sort.filterSelect.toMap()) }
    val applyFilter: (Map<String, String>) -> Unit = onConfirm
    AVBoxBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.filter_title, sort.name ?: ""),
        cancelText = stringResource(R.string.common_cancel),
        confirmText = stringResource(R.string.common_confirm),
        onConfirm = { applyFilter(selection) },
    ) {
        val dismissAnimatedThen = LocalSheetDismissThen.current
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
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
                    verticalArrangement = Arrangement.spacedBy(4.dp),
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
                            colors = MaterialTheme.colorScheme.filterChipColors(),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Start,
            ) {
                TextButton(onClick = { dismissAnimatedThen { applyFilter(emptyMap()) } }) {
                    Text(stringResource(R.string.filter_clear))
                }
            }
        }
    }
}
