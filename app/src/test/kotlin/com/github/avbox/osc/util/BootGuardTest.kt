package com.github.avbox.osc.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootGuardTest {

    companion object {
        private const val LOAD = 5_000L

        private fun frame(className: String, method: String): StackTraceElement =
            StackTraceElement(className, method, "$className.java", 1)

        private fun crashWith(vararg frames: StackTraceElement): RuntimeException =
            RuntimeException("crash").apply {
                stackTrace = Array(frames.size) { frames[it] }
            }
    }

    @Test
    fun startupCrash_disablesAfterSingleAttempt() {
        assertTrue(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD + 28, true))
    }

    @Test
    fun startupCrash_atThresholdCounts() {
        assertTrue(BootGuard.crashedDuringStartup(LOAD + 10_000, LOAD))
        assertTrue(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD + 10_000, true))
    }

    @Test
    fun slowCrash_oneMillisecondPastThreshold_doesNotDisable() {
        assertFalse(BootGuard.crashedDuringStartup(LOAD + 10_001, LOAD))
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD + 10_001, false))
    }

    @Test
    fun slowCrash_singleAttemptNeverDisables() {
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD + 60_000, false))
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 2, LOAD + 60_000, false))
    }

    @Test
    fun repeatedLoads_disableAtFallbackThreshold() {
        assertTrue(BootGuard.shouldDisable("/x/spider.jar", 3, LOAD + 60_000, false))
    }

    @Test
    fun noCrashNeverDisables() {
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 9, 0, true))
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 9, -1, true))
    }

    @Test
    fun crashWithoutLoadingJarNeverDisables() {
        assertFalse(BootGuard.shouldDisable("", 4, LOAD + 1, true))
        assertFalse(BootGuard.shouldDisable(null, 4, LOAD + 1, true))
    }

    @Test
    fun crashBeforeLoadStartIsNotStartupCrash() {
        assertFalse(BootGuard.crashedDuringStartup(LOAD - 1, LOAD))
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD - 1, false))
    }

    @Test
    fun missingLoadStartFallsBackToCount() {
        assertFalse(BootGuard.crashedDuringStartup(LOAD + 1, 0))
        assertFalse(BootGuard.shouldDisable("/x/spider.jar", 1, LOAD + 1, false))
        assertFalse("阈值以下是 2", BootGuard.shouldDisable("/x/spider.jar", 2, LOAD + 1, false))
        assertTrue(BootGuard.shouldDisable("/x/spider.jar", 3, LOAD + 1, false))
    }

    @Test
    fun midSessionSwitchCrash_countsAsLoadStageCrash() {
        val firstLoadOfProcess = LOAD
        val switchLoad = firstLoadOfProcess + 30 * 60_000L
        val crash = switchLoad + 28
        assertTrue(BootGuard.crashedDuringStartup(crash, switchLoad))
        assertTrue(BootGuard.shouldDisable("/x/spider.jar", 1, crash, true))
        assertFalse(
            "拿进程第一次装载当起点(旧写法)会判成 false —— 这正是要修掉的",
            BootGuard.crashedDuringStartup(crash, firstLoadOfProcess),
        )
    }

    @Test
    fun addDisabledSource_dedups() {
        var list = BootGuard.addDisabledSource(ArrayList(), "http://a/1")
        list = BootGuard.addDisabledSource(list, "http://a/1")
        assertEquals(1, list.size)
        assertEquals("http://a/1", list[0])
    }

    @Test
    fun addDisabledSource_ignoresBlank() {
        assertTrue(BootGuard.addDisabledSource(ArrayList(), "").isEmpty())
        assertTrue(BootGuard.addDisabledSource(ArrayList(), null).isEmpty())
    }

    @Test
    fun removeDisabledSource_removesMatch() {
        var list = BootGuard.removeDisabledSource(arrayListOf("http://a/1", "http://b/2"), "http://a/1")
        assertEquals(1, list.size)
        assertEquals("http://b/2", list[0])
    }

    @Test
    fun removeDisabledSource_missingIsNoop() {
        val list = arrayListOf("http://a/1")
        assertEquals(1, BootGuard.removeDisabledSource(list, "http://z/9").size)
        assertEquals(1, BootGuard.removeDisabledSource(list, "").size)
    }

    @Test
    fun blacklist_toleratesNullList() {
        val noList: ArrayList<String>? = null
        assertEquals(1, BootGuard.addDisabledSource(noList, "http://a/1").size)
        assertTrue(BootGuard.removeDisabledSource(noList, "http://a/1").isEmpty())
    }

    @Test
    fun withinLoadWindow_onlyNativeCrashRightAfterLoadCounts() {
        assertTrue(BootGuard.withinLoadWindow(LOAD + 8_000, LOAD))
        assertFalse("超过 8 秒就不再归因给该 jar", BootGuard.withinLoadWindow(LOAD + 8_001, LOAD))
        assertFalse(BootGuard.withinLoadWindow(LOAD - 1, LOAD))
        assertFalse(BootGuard.withinLoadWindow(LOAD + 1, 0))
    }

    @Test
    fun pickSource_followsJarScope() {
        assertEquals("live", BootGuard.pickSource(BootGuard.SCOPE_LIVE, "live", "vod"))
        assertEquals("vod", BootGuard.pickSource(BootGuard.SCOPE_VOD, "live", "vod"))
        assertEquals("live", BootGuard.pickSource("", "live", "vod"))
        assertEquals("vod", BootGuard.pickSource("", "", "vod"))
        assertEquals("", BootGuard.pickSource("", "", ""))
        assertEquals("", BootGuard.pickSource(null, null, null))
        assertEquals("vod", BootGuard.pickSource(BootGuard.SCOPE_LIVE, "", "vod"))
        assertEquals("live", BootGuard.pickSource(BootGuard.SCOPE_VOD, "live", ""))
    }

    @Test
    fun resolveSourceUrl_prefersOwningSubscription() {
        assertEquals("http://a/main", BootGuard.resolveSourceUrl("http://a/line2", "http://a/main", true))
        assertEquals("http://a/line2", BootGuard.resolveSourceUrl("http://a/line2", "http://a/main", false))
        assertEquals("http://a/main", BootGuard.resolveSourceUrl("http://a/main", "", true))
        assertEquals("", BootGuard.resolveSourceUrl(null, null, true))
    }

    @Test
    fun removeDisabledJar_blankUrlKeepsEntries() {
        var list = BootGuard.addDisabledJar(ArrayList(), "http://a/1", "/x/a.jar")
        list = BootGuard.addDisabledJar(list, "http://b/2", "/x/b.jar")
        assertEquals(2, BootGuard.removeDisabledJar(list, "").size)
        assertEquals(2, BootGuard.removeDisabledJar(list, null).size)
    }

    @Test
    fun addDisabledJar_keepsSourceAndDedups() {
        val list = BootGuard.addDisabledJar(ArrayList(), "http://a/1", "/x/a.jar")
        assertEquals(1, list.size)
        assertEquals("http://a/1\t/x/a.jar", list[0])
        assertEquals(1, BootGuard.addDisabledJar(list, "http://a/1", "/x/a.jar").size)
    }

    @Test
    fun addDisabledJar_ignoresBlankJar() {
        assertTrue(BootGuard.addDisabledJar(ArrayList(), "http://a/1", "").isEmpty())
        assertTrue(BootGuard.addDisabledJar(ArrayList(), "http://a/1", null).isEmpty())
    }

    @Test
    fun removeDisabledJar_dropsOnlyThatSource() {
        var list = BootGuard.addDisabledJar(ArrayList(), "http://a/1", "/x/a.jar")
        list = BootGuard.addDisabledJar(list, "http://b/2", "/x/b.jar")
        val left = BootGuard.removeDisabledJar(list, "http://a/1")
        assertEquals(1, left.size)
        assertEquals("http://b/2\t/x/b.jar", left[0])
        assertTrue(BootGuard.removeDisabledJar(null, "http://a/1").isEmpty())
    }

    @Test
    fun uiCrashIsNotSourceRelated() {
        val crash = crashWith(
            frame("java.util.ArrayList\$Itr", "checkForComodification"),
            frame("com.github.avbox.osc.ui.page.SettingsPageKt", "SettingsPage\$lambda\$6\$0\$1\$3"),
            frame("androidx.compose.runtime.internal.ComposableLambdaImpl", "invoke"),
            frame("com.github.avbox.osc.ui.components.SettingsGroupKt", "SettingsCard"),
            frame("androidx.compose.runtime.Recomposer", "performRecompose"),
            frame("androidx.compose.ui.platform.AndroidUiFrameClock\$withFrameNanos\$2\$callback\$1", "doFrame"),
            frame("android.view.Choreographer\$CallbackRecord", "run"),
            frame("android.os.Handler", "dispatchMessage"),
            frame("android.os.Looper", "loop"),
            frame("android.app.ActivityThread", "main"),
            frame("java.lang.reflect.Method", "invoke"),
            frame("com.android.internal.os.RuntimeInit\$MethodAndArgsCaller", "run"),
            frame("com.android.internal.os.ZygoteInit", "main"),
        )
        assertFalse(BootGuard.looksSourceRelated(crash))
    }

    @Test
    fun frameworkCrashTailIsNotSourceRelated() {
        val crash = crashWith(
            frame("androidx.compose.runtime.Recomposer", "run"),
            frame("com.android.internal.os.RuntimeInit", "main"),
            frame("com.android.internal.os.ZygoteInit", "main"),
        )
        assertFalse(BootGuard.looksSourceRelated(crash))
    }

    @Test
    fun uiStackWithSpiderFrameIsStillSourceRelated() {
        val crash = crashWith(
            frame("androidx.compose.runtime.Recomposer", "run"),
            frame("com.github.avbox.osc.ui.page.SettingsPageKt", "SettingsPage"),
            frame("com.github.catvod.spider.GoProxy", "<clinit>"),
            frame("com.android.internal.os.RuntimeInit", "main"),
        )
        assertTrue(BootGuard.looksSourceRelated(crash))
    }

    @Test
    fun spiderCrashIsSourceRelated() {
        val crash = crashWith(
            frame("com.github.catvod.spider.GoProxy", "<clinit>"),
            frame("com.github.catvod.crawler.JarLoader", "invokeInit"),
            frame("java.lang.Thread", "run"),
        )
        assertTrue(BootGuard.looksSourceRelated(crash))
    }

    @Test
    fun causeChainIsScanned() {
        val inner = crashWith(frame("com.github.catvod.spider.DouDou", "homeContent"))
        val outer = RuntimeException(
            "wrapped",
            inner,
        ).apply {
            stackTrace = arrayOf(frame("com.github.avbox.osc.ui.page.HomeViewModel", "loadHome"))
        }
        assertTrue(BootGuard.looksSourceRelated(outer))
    }

    @Test
    fun suppressedChainIsScanned() {
        val crash = crashWith(frame("androidx.compose.runtime.ComposerImpl", "applyChanges"))
        val suppressed = crashWith(frame("com.github.catvod.spider.GoProxy", "init"))
        crash.addSuppressed(suppressed)
        assertTrue(BootGuard.looksSourceRelated(crash))
    }

    @Test
    fun hostOnlyCrashIsNotSourceRelated() {
        val utilCrash = crashWith(
            frame("java.lang.NoSuchMethodError", "<init>"),
            frame("com.github.avbox.osc.util.FileUtils", "copyFile"),
            frame("com.github.avbox.osc.api.ApiConfig", "loadConfig"),
            frame("com.github.avbox.osc.sourcedata.SourceHelper", "fillSource"),
            frame("com.android.internal.os.RuntimeInit", "main"),
        )
        assertFalse(BootGuard.looksSourceRelated(utilCrash))
        val playerCrash = crashWith(
            frame("com.github.avbox.osc.player.PlaybackEngine", "onPlayerError"),
            frame("android.os.Handler", "dispatchMessage"),
            frame("com.android.internal.os.RuntimeInit", "main"),
        )
        assertFalse(BootGuard.looksSourceRelated(playerCrash))
    }

    @Test
    fun unknownCrashCountsAsSourceRelated() {
        val empty = crashWith()
        assertTrue(BootGuard.looksSourceRelated(empty))
        assertTrue(BootGuard.looksSourceRelated(null))
    }

    @Test
    fun okioAssertionIsRecoverable() {
        // 真机栈顶（2026-12，下载 jar 代理资源时反复重启）
        val crash = AssertionError().apply {
            stackTrace = arrayOf(
                frame("okio.AsyncTimeout", "setTimeoutAt\$okio"),
                frame("okio.AsyncTimeout\$Companion", "insertIntoQueue"),
                frame("okio.AsyncTimeout", "enter"),
                frame("okio.internal.DefaultSocket\$SocketSource", "read"),
                frame("okhttp3.internal.http1.Http1ExchangeCodec\$FixedLengthSource", "close"),
                frame("com.github.catvod.spider.merge.pg", "zH"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertTrue(BootGuard.isRecoverableVendorFailure(crash))
    }

    @Test
    fun okioAssertionInCauseChainIsRecoverable() {
        val inner = AssertionError().apply {
            stackTrace = arrayOf(frame("okio.AsyncTimeout", "setTimeoutAt\$okio"))
        }
        val outer = RuntimeException("wrapped", inner).apply {
            stackTrace = arrayOf(frame("com.github.catvod.spider.merge.dy", "run"))
        }
        assertTrue(BootGuard.isRecoverableVendorFailure(outer))
    }

    @Test
    fun okioFollowUpFailuresAreRecoverable() {
        // ① 之后 state 停在 IN_QUEUE，同一连接被复用会继续抛这两条 —— 只接 ① 挡不住崩溃循环
        val unbalanced = IllegalStateException("Unbalanced enter/exit").apply {
            stackTrace = arrayOf(
                frame("okio.AsyncTimeout", "enter"),
                frame("okio.internal.DefaultSocket\$SocketSource", "read"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertTrue(BootGuard.isRecoverableVendorFailure(unbalanced))
        val failedRequirement = IllegalArgumentException("Failed requirement.").apply {
            stackTrace = arrayOf(
                frame("okio.PriorityQueue", "remove"),
                frame("okio.AsyncTimeout", "exit"),
                frame("okio.internal.DefaultSocket\$SocketSource", "read"),
            )
        }
        assertTrue(BootGuard.isRecoverableVendorFailure(failedRequirement))
    }

    @Test
    fun nonInvariantThrowablesAreNotReclaimed() {
        // SocketTimeoutException 是正常业务信号（readTimeout 生效），不能被当成"内部不变量被破坏"
        val timeout = java.net.SocketTimeoutException("timeout").apply {
            stackTrace = arrayOf(frame("okio.SocketAsyncTimeout", "newTimeoutException"))
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(timeout))
        // okio 抛出的其他 ISE（文案不在已知形态里）也不接
        val otherIse = IllegalStateException("something else").apply {
            stackTrace = arrayOf(frame("okio.AsyncTimeout", "enter"))
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(otherIse))
    }

    @Test
    fun okioFramesNotAtThrowSiteAreNotReclaimed() {
        // 宿主用自己的文案抛 ISE/IAE、栈中段碰巧经过 okio：栈顶不是 okio ⇒ 不接
        val hostIse = IllegalStateException("Unbalanced enter/exit").apply {
            stackTrace = arrayOf(
                frame("com.github.avbox.osc.offline.OfflineProgressiveDownloader", "write"),
                frame("okio.RealBufferedSource", "read"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(hostIse))
    }

    @Test
    fun hostAssertionWithoutOkioTopFrameIsNotReclaimed() {
        // 业务代码里的 assert(...) 失败（栈顶在宿主帧）必须照旧崩掉留现场
        val crash = AssertionError().apply {
            stackTrace = arrayOf(
                frame("com.github.avbox.osc.offline.OfflineSegmentedDownloader", "downloadRange"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(crash))
    }

    @Test
    fun obfuscatedTopFrameWithOkioBelowIsRecoverable() {
        // 真机栈（2026-12-15 15:58 / 12-16 13:30，release 包）：jar 是预编译 dex，
        // okio 被 R8 内联进 jar 自己的类 ⇒ 栈顶是混淆帧 `wv.l(r8-map-id-...)`，
        // okio 只剩栈中段。旧判据（只看栈顶前缀）在这台机器上恒判 false，进程被反复杀。
        val crash = AssertionError().apply {
            stackTrace = arrayOf(
                frame("wv", "l"),
                frame("okio.AsyncTimeout", "setTimeoutAt\$okio"),
                frame("okio.AsyncTimeout\$Companion", "insertIntoQueue"),
                frame("okio.AsyncTimeout", "enter"),
                frame("okio.internal.DefaultSocket\$SocketSource", "read"),
                frame("okhttp3.internal.http1.Http1ExchangeCodec\$FixedLengthSource", "read"),
                frame("com.github.catvod.spider.merge.pg", "yq"),
                frame("com.github.catvod.spider.merge.H", "run"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertTrue(BootGuard.isRecoverableVendorFailure(crash))
    }

    @Test
    fun hostFrameAnywhereBlocksReclaim() {
        // 栈里有宿主帧 ⇒ 抛点可能在宿主侧（assert / require / 状态检查），一律不回收，
        // 即使中段有 okio 帧
        val crash = AssertionError().apply {
            stackTrace = arrayOf(
                frame("wv", "l"),
                frame("com.github.avbox.osc.offline.OfflineHlsDownloader", "downloadFile"),
                frame("okio.AsyncTimeout", "enter"),
                frame("okio.internal.DefaultSocket\$SocketSource", "read"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(crash))
    }

    @Test
    fun obfuscatedFrameWithoutOkioIsNotReclaimed() {
        // 纯混淆帧、栈里根本没有 okio ⇒ 无从归因，照旧崩掉
        val crash = AssertionError().apply {
            stackTrace = arrayOf(
                frame("wv", "l"),
                frame("com.github.catvod.spider.merge.H", "run"),
                frame("java.lang.Thread", "run"),
            )
        }
        assertFalse(BootGuard.isRecoverableVendorFailure(crash))
    }

    @Test
    fun nullThrowableIsNotReclaimed() {
        assertFalse(BootGuard.isRecoverableVendorFailure(null))
    }
}
