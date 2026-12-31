package com.github.avbox.osc.util

object HostProxyPort {

    @Volatile
    private var port: Int = 0

    fun set(value: Int) {
        if (value > 0) port = value
    }

    fun current(): Int = port

    fun isHostProxyUrl(url: String?, knownPort: Int = port): Boolean {
        if (url == null || knownPort <= 0) return false
        return url.startsWith("http://127.0.0.1:" + knownPort + "/") ||
            url.startsWith("http://localhost:" + knownPort + "/") ||
            url.startsWith("https://127.0.0.1:" + knownPort + "/") ||
            url.startsWith("https://localhost:" + knownPort + "/")
    }
}
