package com.zpro.avbox.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zpro.avbox.R
import com.zpro.avbox.player.state.SelectDialogState

@Composable
fun PlayerSelectDialog(
    dialogState: SelectDialogState,
    onDismiss: () -> Unit,
) {
    PlayerDialog(onDismiss = onDismiss, title = dialogState.tip) {
        val dismiss = LocalPlayerSheetDismiss.current
        SheetPanel() {
            // 与设置页的选项列表同构：一整张分组卡片 + 单选圆钮
            LazyColumn(
                Modifier.heightIn(max = playerDim(R.dimen.vs_410)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(dialogState.items.size) { index ->
                    // 音轨 / 视轨 / 线路等纯选项列表：用与搜索结果同样的紧凑行高。
                    // 这些行只有一行标题 + 单选圆钮，套用设置行的 76dp 会显得上下留白过多。
                    SheetSelectOptionRow(
                        title = dialogState.items[index],
                        position = settingsCardPosition(index, dialogState.items.size),
                        selected = index == dialogState.defaultIndex,
                        onClick = {
                            if (index != dialogState.defaultIndex) {
                                dialogState.onSelected(index)
                                dismiss()
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(playerDim(R.dimen.vs_30)))
        }
    }
}