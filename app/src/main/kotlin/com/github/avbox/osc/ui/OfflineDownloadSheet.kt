package com.github.avbox.osc.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.ui.page.CouiConfirmDialog
import com.github.avbox.shared.ui.resources.*
import org.jetbrains.compose.resources.stringResource

/**
 * 详情页「下载」弹层（app 层桥接）：状态全部由 [DetailViewModel] 持有，
 * 弹层本体与选集 sheet 同构（分组 chip + 分页网格），由共享层渲染。
 * 注意：弹层必须常驻组合，关闭时只把 visible 置 false，隐藏动画才不会被提前卸载掉。
 */
@Composable
internal fun OfflineDownloadSheet(vm: DetailViewModel) {
    val show by vm.offlineSheet.collectAsStateWithLifecycle()
    val notice by vm.offlineNotice.collectAsStateWithLifecycle()
    val cachedIndices by vm.offlineCachedIndices.collectAsStateWithLifecycle()
    val queuedIndices by vm.offlineQueuedIndices.collectAsStateWithLifecycle()
    val clean by vm.episodeNameClean.collectAsStateWithLifecycle()
    val cleanEpoch by vm.cleanEpoch.collectAsStateWithLifecycle()
    val info: VodInfo? = vm.vodUi.collectAsStateWithLifecycle().value?.info

    val visible = remember { mutableStateOf(false) }
    LaunchedEffect(show) { visible.value = show }

    // 记录上次弹层内容，关闭动画期间 info 不能为空
    var lastInfo by remember { mutableStateOf<VodInfo?>(null) }
    if (info != null) lastInfo = info
    val sheetInfo = info ?: lastInfo
    if (sheetInfo != null) {
        CouiOfflineDownloadSheet(
            visible = visible,
            info = sheetInfo,
            clean = clean,
            cleanEpoch = cleanEpoch,
            cachedIndices = cachedIndices,
            queuedIndices = queuedIndices,
            onConfirm = { selected -> vm.enqueueOfflineDownload(selected.toList()) },
            onDismiss = vm::closeOfflineSheet,
        )
    }

    var noticeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(notice) { noticeVisible = notice }
    if (notice || noticeVisible) {
        OfflineNoticeDialog(
            visible = noticeVisible,
            onAccept = vm::acceptOfflineNotice,
            onDismiss = vm::dismissOfflineNotice,
        )
    }
}

@Composable
private fun OfflineNoticeDialog(
    visible: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    CouiConfirmDialog(
        visible = visible,
        title = stringResource(Res.string.offline_notice_title),
        message = stringResource(Res.string.offline_notice_message),
        confirmText = stringResource(Res.string.offline_notice_accept),
        dismissText = stringResource(Res.string.common_cancel),
        onConfirm = onAccept,
        onDismiss = onDismiss,
    )
}
