package com.zpro.avbox.player

import com.zpro.avbox.bean.SourceBean
import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.player.state.PlaybackSettingsState
import com.zpro.avbox.player.thirdparty.PlayerCatalog
import com.zpro.avbox.util.KVKeys
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.PlaybackSpeed
import com.zpro.avbox.util.PlaybackTimeMarks
import org.json.JSONObject

class PlaybackConfigDelegate(private val host: Host) {

    interface Host {
        fun vod(): VodInfo?

        fun sourceBean(): SourceBean?

        fun playerCfg(): JSONObject?

        fun sourceKey(): String

        fun setPlayerCfg(cfg: JSONObject)

        fun commitPlayerCfg(mutate: (JSONObject) -> Unit, persist: Boolean): Boolean

        fun attemptState(): PlaybackAttemptState

        fun updateAttemptState(block: (PlaybackAttemptState) -> PlaybackAttemptState)
    }

    fun initPlayerCfg() {
        val cfg = try {
            JSONObject(requireNotNull(host.vod()).playerCfg)
        } catch (th: Throwable) {
            JSONObject()
        }
        try {
            if (!cfg.has("pl")) {
                val source = host.sourceBean()
                val sourcePlayerType = if (source == null) -1 else source.playerType
                cfg.put("pl", if (sourcePlayerType == -1) (KV.get(KVKeys.PLAY_TYPE, 2) as Int) else sourcePlayerType)
            }
            val configuredType = cfg.optInt("pl", 2)
            if (configuredType == 0 || configuredType == 1 || !PlayerCatalog.exists(configuredType)) {
                cfg.put("pl", 2)
            }
            cfg.put("pr", KV.get(KVKeys.PLAY_RENDER, 1))
            if (cfg.optInt("exoSet", 0) == 0) {
                cfg.put("exo", KV.get(KVKeys.EXO_DECODE, "硬解码")) // i18n: keep
            }
            if (!cfg.has("sc")) {
                cfg.put("sc", KV.get(KVKeys.PLAY_SCALE, 0))
            }
            if (!cfg.has("st")) {
                cfg.put("st", 0)
            }
            if (!cfg.has("et")) {
                cfg.put("et", 0)
            }
            applySharedTimeMarks(cfg)
            applySharedSpeed(cfg)
        } catch (th: Throwable) {
            AppLog.d("PlaybackController", "initPlayerCfg fill-up failed, keep parsed part")
        }
        host.setPlayerCfg(cfg)
    }

    /**
     * 片头/片尾以共享存储为准：在线播放与离线缓存播放的同一剧集共用一份。
     * 共享存储还没有记录时（本次升级前的老数据），用历史行里的播放参数补种。
     */
    private fun applySharedTimeMarks(cfg: JSONObject) {
        val sourceKey = host.sourceKey()
        val vodId = host.vod()?.id
        val marks = PlaybackTimeMarks.read(sourceKey, vodId)
        if (marks != null) {
            cfg.put("st", marks.startSec)
            cfg.put("et", marks.endSec)
            return
        }
        val start = cfg.optInt("st", 0)
        val end = cfg.optInt("et", 0)
        if (start != 0 || end != 0) {
            PlaybackTimeMarks.writeIfChanged(sourceKey, vodId, start, end)
        }
    }

    /**
     * 倍速以共享存储为准：在线播放与离线缓存播放的同一部剧共用一份。
     *
     * 优先级：共享存储（用户单独调过）→ 历史行带 `spSet=1` 的单独设置 → 设置页「默认倍速」。
     * 套用默认值时写入 `spSet=0`，它不会被当成这部剧的单独设置落盘，之后改全局默认仍然生效。
     * `spSet` 缺失且 sp≠1.0 属于本次升级前的老数据：迁移一次到共享存储。
     */
    private fun applySharedSpeed(cfg: JSONObject) {
        val sourceKey = host.sourceKey()
        val vodId = host.vod()?.id
        val shared = PlaybackSpeed.read(sourceKey, vodId)
        if (shared != null) {
            cfg.put("sp", shared.toDouble())
            cfg.put("spSet", 1)
            return
        }
        val migrated = !cfg.has("spSet") && cfg.optDouble("sp", 1.0).toFloat() != 1.0f
        if (cfg.optInt("spSet", 0) == 1 || migrated) {
            // 单独设置过：补种到共享存储，保持用户原值。
            PlaybackSpeed.writeIfChanged(sourceKey, vodId, cfg.optDouble("sp", 1.0).toFloat())
            cfg.put("spSet", 1)
            return
        }
        cfg.put("sp", PlaybackSettingsState.defaultSpeed.toDouble())
        cfg.put("spSet", 0)
    }

    fun setAllowSwitchPlayer(allow: Boolean) {
        host.updateAttemptState {
            if (allow) it.copy(allowSwitchPlayer = true) else it.copy(allowSwitchPlayer = false, autoSwitchedPlayerType = -1)
        }
    }

    fun setAllowDecodeFallback(allow: Boolean) {
        if (allow) return
        host.updateAttemptState { it.copy(hasAutoSwitchedDecode = true, autoSwitchedDecodeOld = null) }
    }

    fun playerCfgForPersist(): JSONObject? {
        val cfg = host.playerCfg() ?: return null
        return try {
            val copy = JSONObject(cfg.toString())
            val st = host.attemptState()
            if (st.autoSwitchedPlayerType >= 0) {
                copy.put("pl", st.autoSwitchedPlayerType)
            }
            if (st.autoSwitchedDecodeOld != null) {
                copy.put(st.autoSwitchedDecodeKey, st.autoSwitchedDecodeOld)
            }
            copy
        } catch (th: Throwable) {
            cfg
        }
    }

    fun syncDecodeFromGlobal() {
        val cfg = host.playerCfg() ?: return
        val st = host.attemptState()
        val autoExo = st.autoSwitchedDecodeOld != null && "exo" == st.autoSwitchedDecodeKey
        if (cfg.optInt("exoSet", 0) != 0 || autoExo) return
        val global = KV.get(KVKeys.EXO_DECODE, "硬解码") // i18n: keep
        if (cfg.optString("exo", "") == global) return
        host.commitPlayerCfg({ it.put("exo", global) }, false)
    }
}
