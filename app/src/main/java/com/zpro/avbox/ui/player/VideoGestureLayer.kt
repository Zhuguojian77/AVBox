package com.zpro.avbox.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.zpro.avbox.player.gesture.GestureVerdict
import com.zpro.avbox.player.gesture.VERBOSE_GESTURE_LOG
import com.zpro.avbox.player.gesture.VideoGestureHandler
import com.zpro.avbox.player.gesture.VideoGestureSession
import com.zpro.avbox.util.AppLog
import kotlinx.coroutines.withTimeoutOrNull

fun Modifier.videoGestureLayer(
    handler: VideoGestureHandler,
    sessionProvider: (IntSize, downY: Float) -> VideoGestureSession?,
    onTapPending: () -> Unit = {},
): Modifier = composed {
    // 尺寸必须放在 `remember` 里：`composed` 每次重组都会重跑，裸 var 会被重置成 Zero，
    // 而 `onSizeChanged` 只在尺寸真的变化时才回调 ⇒ 重组后手势层拿到的尺寸永久为 0，
    // session 为空，单击/滑动全部被忽略（旋转触发重组后「点屏幕唤不出控件」即此）。
    val sizeState = remember { mutableStateOf(IntSize.Zero) }
    val provider by rememberUpdatedState(sessionProvider)
    val tapPending by rememberUpdatedState(onTapPending)
    // 同一个 handler 复用同一个指针输入块：块实例变化会让 pointerInput 重启协程，
    // 重启后既不保证继续收事件，也会丢掉本次按下。
    val block: suspend PointerInputScope.() -> Unit = remember(handler) {
        {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                val snapshot = provider(sizeState.value, down.position.y) ?: return@awaitEachGesture
                if (handler.beginSession(snapshot, down.position.x, down.position.y) ==
                    GestureVerdict.IGNORE
                ) {
                    return@awaitEachGesture
                }

                var firstUp = false
                var sawMove = false
                var lastMoveAt = 0L
                val longPressWon = withTimeoutOrNull(handler.longPressTimeoutMs) {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Final)
                        val c = e.changes.firstOrNull { it.id == down.id } ?: continue
                        if (!c.pressed) {
                            firstUp = true
                            return@withTimeoutOrNull false
                        }
                        sawMove = true
                        lastMoveAt = System.currentTimeMillis()
                        if (!c.isConsumed) handler.onMove(c.position.x, c.position.y, 8f)
                        if (handler.hasMoved) return@withTimeoutOrNull false
                    }
                    @Suppress("UNREACHABLE_CODE") true
                }

                if (longPressWon == null && !firstUp) {
                    handler.maybeLongPress()
                }

                if (!firstUp) {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Final)
                        val c = e.changes.firstOrNull { it.id == down.id } ?: continue
                        if (!c.pressed) break
                        sawMove = true
                        lastMoveAt = System.currentTimeMillis()
                        if (!c.isConsumed) {
                            if (handler.onMove(c.position.x, c.position.y, 8f)) c.consume()
                        }
                    }
                }

                val quietMs = System.currentTimeMillis() - lastMoveAt
                val cancelled = !handler.isLongPressing && (!sawMove || quietMs > CANCEL_QUIET_MS)
                if (VERBOSE_GESTURE_LOG) {
                    AppLog.i(
                        "echo-gesture: sawMove=" + sawMove + " quietMs=" + quietMs +
                            " mode=" + handler.currentMode + " cancelled=" + cancelled +
                            " fromTopBand=" + snapshot.fromTopBand,
                    )
                }

                val result = handler.endSession(cancelled, System.currentTimeMillis())

                if (result == VideoGestureHandler.EndResult.TAP_PENDING) {
                    tapPending()
                }
            }
        }
    }
    this
        .onSizeChanged { sizeState.value = it }
        .pointerInput(handler) { block() }
}

private const val CANCEL_QUIET_MS = 50L
