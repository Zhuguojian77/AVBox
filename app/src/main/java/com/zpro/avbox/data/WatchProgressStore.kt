package com.zpro.avbox.data

import com.zpro.avbox.bean.VodInfo
import com.zpro.avbox.util.HistoryHelper
import com.zpro.avbox.util.KV
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.MD5
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

object WatchProgressStore {

    private const val WRITER_THREAD_NAME = "vod-progress-writer"

    private val writer: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable -> Thread(runnable, WRITER_THREAD_NAME) }
    }

    private val cache: CacheRepository by lazy { AppGraph.cacheRepository }

    private val indexLock = Any()

    private val lastDurations = ConcurrentHashMap<String, Long>()

    private val memoryPositions = ConcurrentHashMap<String, Long>()

    private const val TRIM_INTERVAL_MS = 60_000L

    private var lastTrimAt = 0L

    private val discardedKeys: MutableSet<String> = HashSet()

    private fun submit(task: suspend () -> Unit): Boolean {
        return try {
            writer.execute {
                try {
                    runBlocking { task() }
                } catch (th: Throwable) {
                    AppLog.e("WatchProgressStore", "echo-progress write failed: " + th, th)
                }
            }
            true
        } catch (th: Throwable) {
            AppLog.e("WatchProgressStore", "echo-progress submit failed: " + th, th)
            false
        }
    }

    suspend fun <T> submitAndAwait(block: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        val accepted = submit {
            try {
                result.complete(block())
            } catch (th: Throwable) {
                result.completeExceptionally(th)
            }
        }
        if (!accepted) result.completeExceptionally(IllegalStateException("echo-progress queue rejected"))
        return result.await()
    }

    @JvmStatic
    fun memoryProgress(progressKey: String?): Long? {
        if (progressKey.isNullOrEmpty()) return null
        return memoryPositions[md5(progressKey)]
    }

    @JvmStatic
    fun rememberRead(progressKey: String?, positionMs: Long) {
        if (progressKey.isNullOrEmpty() || positionMs <= 0L) return
        memoryPositions.putIfAbsent(md5(progressKey), positionMs)
    }

    @JvmStatic
    fun ownerOf(vod: VodInfo?): String? {
        if (vod == null) return null
        return ownerOf(vod.sourceKey, vod.id)
    }

    @JvmStatic
    fun ownerOf(sourceKey: String?, vodId: String?): String? {
        if (sourceKey.isNullOrEmpty() || vodId.isNullOrEmpty()) return null
        return sourceKey + "|" + vodId
    }

    @JvmStatic
    fun save(owner: String?, progressKey: String?, positionMs: Long, durationMs: Long): Boolean {
        if (progressKey.isNullOrEmpty()) return false
        if (positionMs <= 0) {
            clear(owner, progressKey)
            return false
        }
        if (isDiscarded(progressKey)) {
            AppLog.i("echo-progress save dropped (discarded) pos=" + positionMs + " key=" + progressKey)
            return false
        }
        if (HistoryHelper.isIncognito()) return false
        if (WatchProgressRules.decide(positionMs, resolveDuration(owner, durationMs)) == WatchDecision.SKIP) return false
        val hashed = md5(progressKey)
        memoryPositions[hashed] = positionMs
        return submit {
            if (isDiscarded(progressKey) || HistoryHelper.isIncognito()) {
                memoryPositions.remove(hashed)
                return@submit
            }
            memoryPositions[hashed] = positionMs
            cache.save(hashed, positionMs)
            remember(owner, progressKey)
        }
    }

    @JvmStatic
    fun canRecord(progressKey: String?): Boolean {
        if (progressKey.isNullOrEmpty()) return false
        if (HistoryHelper.isIncognito()) return false
        return !isDiscarded(progressKey)
    }

    @JvmStatic
    fun noteDuration(owner: String?, durationMs: Long) {
        if (owner.isNullOrEmpty() || durationMs <= 0) return
        synchronized(indexLock) { lastDurations[owner] = durationMs }
    }

    private fun resolveDuration(owner: String?, durationMs: Long): Long {
        if (durationMs > 0) return durationMs
        if (owner.isNullOrEmpty()) return 0L
        synchronized(indexLock) { return lastDurations[owner] ?: 0L }
    }

    @JvmStatic
    fun clear(owner: String?, progressKey: String?, discard: Boolean = false) {
        if (progressKey.isNullOrEmpty()) return
        val hashed = md5(progressKey)
        memoryPositions.remove(hashed)
        submit {
            cache.delete(hashed, 0L)
            memoryPositions.remove(hashed)
            forget(owner, progressKey)
            if (discard) {
                synchronized(indexLock) { discardedKeys.add(hashed) }
            }
        }
    }

    @JvmStatic
    fun inherit(owner: String?, fromKey: String?, toKey: String?, positionMs: Long) {
        if (fromKey.isNullOrEmpty() || toKey.isNullOrEmpty()) return
        if (fromKey == toKey) return
        if (positionMs <= 0) return
        if (HistoryHelper.isIncognito()) return
        if (isDiscarded(toKey)) return
        if (WatchProgressRules.decide(positionMs, 0L) == WatchDecision.SKIP) return
        val toHash = md5(toKey)
        submit {
            if (isDiscarded(toKey) || HistoryHelper.isIncognito()) return@submit
            if (memoryPositions.containsKey(toHash) || cache.get(toHash) != null) return@submit
            memoryPositions[toHash] = positionMs
            cache.save(toHash, positionMs)
            remember(owner, toKey)
        }
    }

    @JvmStatic
    fun clearOwner(owner: String?) {
        if (owner.isNullOrEmpty()) return
        submit {
            val cleared = clearTitleLocked(owner)
            discard(cleared)
            AppLog.i("echo-progress clear-owner owner=" + owner + " eps=" + cleared.size)
            PlaybackPorts.ports?.discardStartedContentOf(listOf(owner))
            if (cleared.isNotEmpty()) PlaybackPorts.ports?.onProgressKeysCleared(cleared)
            PlaybackProgress.forget(owner)
            EpisodeTotals.remove(owner)
            EpisodeProgress.remove(owner)
        }
    }

    @JvmStatic
    fun clearOwners(owners: Collection<String?>) {
        val targets = LinkedHashSet<String>()
        for (owner in owners) {
            if (!owner.isNullOrEmpty()) targets.add(owner)
        }
        if (targets.isEmpty()) return
        val targetList = targets.toList()
        submit {
            val cleared = ArrayList<String>()
            for (owner in targetList) {
                cleared.addAll(clearTitleLocked(owner))
            }
            discard(cleared)
            AppLog.i("echo-progress clear-owners count=" + targetList.size + " eps=" + cleared.size)
            PlaybackPorts.ports?.discardStartedContentOf(targetList)
            if (cleared.isNotEmpty()) PlaybackPorts.ports?.onProgressKeysCleared(cleared)
            for (owner in targetList) {
                PlaybackProgress.forget(owner)
                EpisodeTotals.remove(owner)
                EpisodeProgress.remove(owner)
            }
        }
    }

    @JvmStatic
    fun onPlayStart(progressKey: String?) {
        if (progressKey.isNullOrEmpty()) return
        synchronized(indexLock) { discardedKeys.remove(md5(progressKey)) }
    }

    private fun discard(progressKeys: List<String>) {
        if (progressKeys.isEmpty()) return
        val hashed = progressKeys.map { md5(it) }
        hashed.forEach { memoryPositions.remove(it) }
        synchronized(indexLock) { discardedKeys.addAll(hashed) }
    }

    private fun discardHashed(cacheKeys: List<String>) {
        if (cacheKeys.isEmpty()) return
        synchronized(indexLock) { discardedKeys.addAll(cacheKeys) }
    }

    private fun isDiscarded(progressKey: String): Boolean =
        synchronized(indexLock) { discardedKeys.contains(md5(progressKey)) }

    @JvmStatic
    fun clearAll() {
        submit {
            var titles = 0
            val owners = ArrayList<String>()
            val keys = ArrayList<String>()
            val indexKeys = KV.keys(WatchProgressIndex.KEY_PREFIX).toList()
            for (indexKey in indexKeys) {
                titles++
                val owner = WatchProgressIndex.ownerOf(indexKey)
                owners.add(owner)
                keys.addAll(clearTitleLocked(owner))
            }
            discard(keys)
            PlaybackPorts.ports?.discardStartedContentOf(owners)
            if (keys.isNotEmpty()) PlaybackPorts.ports?.onProgressKeysCleared(keys)
            val stale = cache.clearAllProgress()
            discardHashed(stale)
            memoryPositions.clear()
            AppLog.i("echo-progress clear-all titles=" + titles + " eps=" + keys.size + " stale=" + stale.size)
            PlaybackProgress.forgetAll()
            EpisodeTotals.removeAll()
            EpisodeProgress.clearAll()
        }
    }

    private fun takeTitleLocked(owner: String): List<String> {
        val indexKey = WatchProgressIndex.keyOf(owner)
        val eps = WatchProgressIndex.decode(KV.get(indexKey, ""))?.eps.orEmpty()
        eps.forEach {
            val hashed = md5(it)
            discardedKeys.add(hashed)
            memoryPositions.remove(hashed)
        }
        KV.delete(indexKey)
        return eps
    }

    private suspend fun clearTitleLocked(owner: String): List<String> {
        val eps = synchronized(indexLock) { takeTitleLocked(owner) }
        eps.forEach { cache.delete(md5(it), 0L) }
        return eps
    }

    private fun indexEpisodeLocked(owner: String, ep: String): Boolean = synchronized(indexLock) {
        if (discardedKeys.contains(md5(ep))) {
            false
        } else {
            val key = WatchProgressIndex.keyOf(owner)
            KV.put(key, WatchProgressIndex.withEp(KV.get(key, ""), ep, System.currentTimeMillis()))
            true
        }
    }

    private suspend fun remember(owner: String?, ep: String) {
        if (owner.isNullOrEmpty()) return
        if (!indexEpisodeLocked(owner, ep)) return
        trimCapacityLocked(owner)
    }

    private fun forget(owner: String?, ep: String) {
        if (owner.isNullOrEmpty()) return
        synchronized(indexLock) {
            val key = WatchProgressIndex.keyOf(owner)
            val payload = WatchProgressIndex.withoutEp(KV.get(key, ""), ep)
            if (payload == null) KV.delete(key) else KV.put(key, payload)
        }
    }

    private suspend fun trimCapacityLocked(justSavedOwner: String) {
        val now = System.currentTimeMillis()
        if (now - lastTrimAt < TRIM_INTERVAL_MS) return
        lastTrimAt = now
        val indexKeys = KV.keys(WatchProgressIndex.KEY_PREFIX)
        val entries = ArrayList<Pair<String, Long>>(indexKeys.size)
        for (key in indexKeys) {
            val owner = WatchProgressIndex.ownerOf(key)
            entries.add(owner to (WatchProgressIndex.decode(KV.get(key, ""))?.at ?: 0L))
        }
        val keep = entries.mapTo(HashSet(entries.size + 1)) { it.first }
        val currentOwner = PlaybackPorts.ports?.currentVod()?.let { ownerOf(it) }
        if (!currentOwner.isNullOrEmpty()) keep.add(currentOwner)
        PlaybackProgress.retain(keep)
        EpisodeTotals.retain(keep)
        EpisodeProgress.retain(keep)
        val evicted = WatchProgressIndex.pickEvictions(entries, WatchProgressIndex.MAX_TITLES)
            .filter { it != justSavedOwner && it != currentOwner }
        if (evicted.isEmpty()) return
        PlaybackPorts.ports?.discardStartedContentOf(evicted)
        for (owner in evicted) {
            val keys = clearTitleLocked(owner)
            discard(keys)
            AppLog.i("echo-progress evict owner=" + owner + " eps=" + keys.size)
            PlaybackProgress.forget(owner)
            EpisodeTotals.remove(owner)
            EpisodeProgress.remove(owner)
        }
    }

    private fun md5(key: String): String = requireNotNull(MD5.string2MD5(key)) { "md5 of progress key failed" }
}
