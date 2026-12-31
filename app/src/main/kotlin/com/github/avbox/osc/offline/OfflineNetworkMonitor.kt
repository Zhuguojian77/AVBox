package com.github.avbox.osc.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.github.avbox.osc.util.AppContextHolder

/**
 * 网络变化监听（应用级，与应用同生命周期）。
 *
 * ⚠️ 必须挂在**进程**上而不是缓存前台服务里：服务要为了"等切回 Wi-Fi 自动续跑"而保活，
 * 但只要它在前台就必然在通知栏占一条常驻通知 —— 见 [OfflineNotifyGroup] 的取舍说明。
 * 把监听搬到进程级后：队列排空 → 服务自停 → 通知消失，而网络恢复事件照旧能唤起下载。
 */
object OfflineNetworkMonitor {

    private var callback: ConnectivityManager.NetworkCallback? = null

    /** 幂等：App 启动调一次。 */
    fun start() {
        if (callback != null) return
        val context = AppContextHolder.context() ?: return
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val created = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                val wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                OfflineTaskManager.onNetworkChanged(wifi)
            }

            override fun onLost(network: Network) {
                OfflineTaskManager.onNetworkChanged(false)
            }
        }
        try {
            manager.registerDefaultNetworkCallback(created)
            callback = created
        } catch (th: Throwable) {
            callback = null
        }
    }
}
