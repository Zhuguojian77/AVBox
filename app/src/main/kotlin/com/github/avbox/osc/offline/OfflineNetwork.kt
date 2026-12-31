package com.github.avbox.osc.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 下载网络门禁：仅 Wi-Fi 模式下判断当前是否处于 Wi-Fi。 */
object OfflineNetwork {

    fun isWifiConnected(context: Context?): Boolean {
        if (context == null) return false
        return try {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val network = manager.activeNetwork ?: return false
            val capabilities = manager.getNetworkCapabilities(network) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (th: Throwable) {
            false
        }
    }
}
