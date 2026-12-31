package com.zpro.avbox.api

import android.widget.Toast
import com.github.catvod.Proxy
import com.zpro.avbox.util.HostProxyPort
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.api.ConfigRepository
import com.zpro.avbox.base.App
import com.zpro.avbox.data.CurrentSubscription
import com.zpro.avbox.data.PlaybackPorts
import com.zpro.avbox.io.FileUtils
import com.zpro.avbox.server.ControlManager
import com.zpro.avbox.server.ServerQueryPort
import com.zpro.avbox.server.ServerQueryPorts
import com.zpro.avbox.boot.BootGuard
import com.zpro.avbox.util.KVKeys

import com.zpro.avbox.util.KV
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.MD5
import com.zpro.avbox.util.Probe
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object AppBootstrap {

    sealed interface Boot {
        data object Loading : Boot
        data class Ready(val epoch: Long) : Boot
        data class Error(val msg: String) : Boot
    }

    private val _state = MutableStateFlow<Boot>(Boot.Loading)
    val state: StateFlow<Boot> = _state

    private val subscriptionCidFlow: MutableStateFlow<String> by lazy {
        MutableStateFlow(CurrentSubscription.cid())
    }

    val subscriptionCid: StateFlow<String> get() = subscriptionCidFlow

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bootGeneration = BootGeneration()
    private val initMutex = Mutex()
    private var started = false

    private fun installServerPorts() {
        ServerQueryPorts.ports = object : ServerQueryPort {
            override fun dashData(): String? = App.dashData

            override fun proxyLocal(params: MutableMap<String, String>): Array<Any?>? =
                ApiConfig.get().proxyLocal(params)
        }
        ControlManager.onProxyPortReady = {
            Proxy.set(it)
            HostProxyPort.set(it)
        }
        val startedPort = ControlManager.get().startedPort()
        if (startedPort > 0) {
            Proxy.set(startedPort)
            HostProxyPort.set(startedPort)
        }
    }

    fun start() {
        if (started) return
        started = true
        installServerPorts()
        val generation = bootGeneration.next()
        scope.launch {
            Probe.trace("boot:bootstrapRepair") { FileUtils.repairBogusNativeLibs() }
            Probe.trace("boot:bootstrapBootGuard") { BootGuard.disableBootLoopingSource() }
            Probe.trace("boot:bootstrapServer") { ControlManager.get().startServer() }
            startInit(forceFresh = false, offline = false, generation = generation)
        }
    }

    fun retry() {
        ApiConfig.get().cancelPendingLoads()
        _state.value = Boot.Loading
        startInit(forceFresh = true, offline = false)
    }

    fun continueOffline() {
        _state.value = Boot.Loading
        startInit(forceFresh = false, offline = true)
    }

    fun onApiUrlChanged() {
        val generation = bootGeneration.next()
        ApiConfig.get().cancelPendingLoads()
        _state.value = Boot.Loading
        AppLog.debugI("echo-switch: request")
        scope.launch {
            val startedAt = System.currentTimeMillis()
            ApiConfig.get().invalidateVodConfig()
            AppLog.debugI("echo-switch: invalidate dt=" + (System.currentTimeMillis() - startedAt) + "ms")
            SearchSourcesState.refresh()
            subscriptionCidFlow.value = CurrentSubscription.cid()
            startInit(forceFresh = true, offline = false, generation = generation)
        }
    }

    fun switchVodSubscription(url: String): Boolean {
        val followLive = ApiConfig.isLiveFollowVod()
        // 先落 KV（写入 API_URL + 历史），这一步不能省。
        val sameUrl = ConfigRepository.switchVodSource(url)
        if (sameUrl) {
            // `switchVodSource` 返回 true 只表示「新 URL 与当前一致」，**不代表配置已就绪**：
            // 上一轮 init 可能已失败、或还在跑。旧写法在这里直接 return，调用方
            // （HomeViewModel.switchSubscribe）就会等一个永远不会到来的 Boot.Ready，
            // 卡超时后静默退化。
            ApiConfig.get().invalidateLiveConfig()
        }
        // 两种情况都重跑 init：URL 没变时只是多一次缓存命中，代价可忽略；
        // 顺带推进 generation，把上一轮还在飞的请求标记成 stale。
        onApiUrlChanged()
        return followLive
    }

    private fun startInit(forceFresh: Boolean, offline: Boolean, generation: Long = bootGeneration.next()) {
        scope.launch {
            initMutex.withLock {
                if (!offline && !bootGeneration.isLatest(generation)) {
                    return@withLock
                }
                var dataInitOk = offline
                var jarInitOk = offline
                if (!dataInitOk) {
                    val err = awaitLoadConfig(forceFresh)
                    if (err != null) {
                        if (err == "-1") {
                            dataInitOk = true
                            jarInitOk = true
                        } else {
                            // `stale` = 这次拉取所属的 API_URL 已被换掉（切换订阅 / 切换源 /
                            // 订阅集合跳转都会改写 KV 里的 API_URL）。它不是「配置坏了」，
                            // 而是「这次请求作废」—— 真正的新一轮 init 已经/即将由
                            // onApiUrlChanged 发起。旧写法会把它当 Boot.Error 抛给 UI，
                            // 用户在那零点几秒的窗口里切源就会看到一个「配置加载失败」对话框，
                            // 点重试才恢复，看起来像随机的初始化失败。
                            if (isInitErrorDropped(err, bootGeneration.isLatest(generation))) {
                                AppLog.debugI("echo-boot: drop stale init err=$err")
                                return@withLock
                            }
                            _state.value = Boot.Error(err)
                            return@withLock
                        }
                    } else {
                        if (!bootGeneration.isLatest(generation)) return@withLock
                        dataInitOk = true
                        if (ApiConfig.get().getSpider().isNullOrEmpty()) jarInitOk = true
                    }
                }
                if (dataInitOk && !jarInitOk) {
                    val err = awaitLoadJar()
                    jarInitOk = true
                    if (!err.isNullOrEmpty() && bootGeneration.isLatest(generation)) toast(err)
                }
                if (dataInitOk && jarInitOk && bootGeneration.isLatest(generation)) {
                    ApiConfig.get().warmSearchSpiders()
                    SearchSourcesState.refresh()
                    _state.value = Boot.Ready(generation)
                    if (!offline && !forceFresh) {
                        scheduleConfigRefresh(generation)
                        scheduleLiveConfigRefresh(generation)
                    }
                }
            }
        }
    }

    /** `ConfigLoader` 在发现 API_URL 已被换掉时回的错误码（表示「这次请求作废」而非失败）。 */
    private const val STALE_ERROR = "stale"

    /**
     * 这次 init 的错误是否应当**丢掉**（不展示给用户），而不是当成真正的失败。
     *
     * 两种丢法：
     * 1. 错误本身就是 `stale` —— 请求所属的 API_URL 已被换掉，不是配置坏了；
     * 2. 本轮已不是最新 generation —— 期间又发起了新一轮 init（切源 / 切订阅）。
     *
     * 真失败（拉取超时、HTTP 错误、解析失败、本地源缺失）照旧抛 [Boot.Error] 让用户重试。
     */
    @JvmStatic
    fun isInitErrorDropped(err: String?, isLatestGeneration: Boolean): Boolean {
        if (err == STALE_ERROR) return true
        return !isLatestGeneration
    }

    private const val CONFIG_REFRESH_DELAY_MS = 4_000L

    private fun scheduleConfigRefresh(generation: Long) {
        scope.launch {
            delay(CONFIG_REFRESH_DELAY_MS)
            if (!bootGeneration.isLatest(generation)) return@launch
            ApiConfig.get().refreshConfigIfChanged { newBody, oldBody ->
                applyRefreshedConfig(newBody, oldBody, generation)
            }
        }
    }

    private fun scheduleLiveConfigRefresh(generation: Long) {
        scope.launch {
            delay(CONFIG_REFRESH_DELAY_MS)
            if (!bootGeneration.isLatest(generation)) return@launch
            ApiConfig.get().refreshLiveConfigIfChanged()
        }
    }

    private fun applyRefreshedConfig(newBody: String, oldBody: String, generation: Long) {
        scope.launch {
            initMutex.withLock {
                if (!bootGeneration.isLatest(generation)) return@withLock
                if (PlaybackPorts.ports?.hasAttachedPage() == true) {
                    AppLog.debugI("echo-config-refresh: deferred")
                    return@withLock
                }
                if (oldBody.isEmpty()) {
                    AppLog.debugI("echo-config-refresh: no baseline")
                    return@withLock
                }
                val apiUrl = KV.get(KVKeys.API_URL, "")
                try {
                    ApiConfig.get().applyRefreshedConfig(apiUrl, newBody)
                } catch (th: Throwable) {
                    AppLog.e("AppBootstrap", th)
                    rollbackConfig(apiUrl, oldBody)
                    return@withLock
                }
                if (!ApiConfig.get().getSpider().isNullOrEmpty()) {
                    val jarErr = try {
                        awaitLoadJar()
                    } catch (th: Throwable) {
                        AppLog.e("AppBootstrap", th)
                        "jar load failed"
                    }
                    if (jarErr != null) {
                        rollbackConfig(apiUrl, oldBody)
                        return@withLock
                    }
                }
                ApiConfig.get().warmSearchSpiders()
                SearchSourcesState.refresh()
                AppLog.debugI("echo-config-refresh: applied")
                _state.value = Boot.Ready(bootGeneration.next())
            }
        }
    }

    private fun rollbackConfig(apiUrl: String, oldBody: String) {
        if (oldBody.isEmpty()) return
        try {
            ApiConfig.get().restoreConfigCache(apiUrl, oldBody)
            ApiConfig.get().applyRefreshedConfig(apiUrl, oldBody)
            AppLog.debugI("echo-config-refresh: rollback")
        } catch (th: Throwable) {
            AppLog.e("AppBootstrap", th)
        }
    }

    private fun useCachedConfig(): Boolean {
        val apiUrl = KV.get(KVKeys.API_URL, "")
        if (!apiUrl.startsWith("http://") && !apiUrl.startsWith("https://")) return false
        val app = App.getInstance() ?: return false
        val cache = File(app.filesDir, requireNotNull(MD5.encode(apiUrl)) { "md5 of api url failed" })
        return cache.exists()
    }

    private suspend fun awaitLoadConfig(forceFresh: Boolean): String? {
        return ApiConfig.get().loadConfig(!forceFresh && useCachedConfig())
    }

    private suspend fun awaitLoadJar(): String? {
        return ApiConfig.get().loadJar(false, ApiConfig.get().getSpider())
    }

    private fun toast(msg: String?) {
        if (msg.isNullOrEmpty()) return
        val context = com.zpro.avbox.base.App.getInstance() ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
