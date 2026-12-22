package com.zpro.avbox.sourcedata

import com.zpro.avbox.bean.AbsXml
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceViewModelWiringTest {

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(target) as T
    }

    private fun loader(vm: SourceViewModel, name: String): Any = field<Any>(vm, name)

    @Test
    fun channelsAreTheSameInstancesAcrossFacadeParserAndResolver() {
        val vm = SourceViewModel()
        val parser = field<SourceResultParser>(vm, "resultParser")
        val resolver = field<PushDetailResolver>(vm, "pushDetailResolver")

        assertSame("search 通道身份不符 ⇒ 搜索会走错分投分支", vm.searchResult, field(parser, "searchResult"))
        assertSame("detail 通道身份不符 ⇒ 详情会跳过 push/迅雷后处理", vm.detailResult, field(parser, "detailResult"))
        assertSame("resolver 也必须拿同一个 detail 通道(它自己回投结果)", vm.detailResult, field(resolver, "detailResult"))
        assertSame("解析器与 resolver 必须是同一个 resolver 实例", resolver, field(parser, "pushDetailResolver"))
    }

    @Test
    fun everyLoaderGetsTheFacadeChannelInstance() {
        val vm = SourceViewModel()
        assertSame(vm.sortResult, field(loader(vm, "sortLoader"), "sortResult"))
        assertSame(vm.listResult, field(loader(vm, "listLoader"), "listResult"))
        assertSame(vm.detailResult, field(loader(vm, "detailLoader"), "detailResult"))
        assertSame(vm.searchResult, field(loader(vm, "searchLoader"), "searchResult"))
        assertSame(vm.playResult, field(loader(vm, "playLoader"), "playResult"))
        assertSame(vm.preloadResult, field(loader(vm, "playLoader"), "preloadResult"))
    }

    @Test
    fun sevenChannelsAreDistinctInstances() {
        val vm = SourceViewModel()
        val channels = listOf(
            vm.sortResult, vm.listResult, vm.searchResult, vm.detailResult,
            vm.actionResult, vm.playResult, vm.preloadResult,
        )
        assertEquals("通道被复用会互相串扰(如预载结果顶掉真实取流)", 7, channels.toSet().size)
    }

    @Test
    fun loadersShareTheRuntimeStateCacheInstances() {
        val vm = SourceViewModel()
        val sort = loader(vm, "sortLoader")
        assertSame(
            "extendCache 接线断了 ⇒ 换源清理清了副本、Loader 还在用旧的",
            SourceRuntimeState.extendCache,
            field(sort, "extendCache"),
        )
        assertSame("sortCache 必须就是运行期状态里那一份(上限/access-order 语义靠它)", SourceRuntimeState.sortCache, field(sort, "sortCache"))
        assertSame(SourceRuntimeState.extendCache, field(loader(vm, "listLoader"), "extendCache"))
        assertSame(SourceRuntimeState.extendCache, field(loader(vm, "detailLoader"), "extendCache"))
        assertSame(SourceRuntimeState.extendCache, field(loader(vm, "searchLoader"), "extendCache"))
        assertSame(SourceRuntimeState.extendCache, field(loader(vm, "playLoader"), "extendCache"))
    }

    /**
     * 两个实例的 `searchResult` 是**互不相通**的通道。
     *
     * 这条用例锁住一个曾经真实存在的 bug：详情页的「换源」候选原先用的是一个独立的
     * `SourceViewModel` 实例发起搜索，而页面只订阅了主实例的 `searchResult`，
     * 于是响应全落进无人接收的流 —— 换源面板永远只剩当前一条源。
     * 只要有人再引入第二个实例持有搜索结果，这里就会立刻变得不成立。
     */
    @Test
    fun separateInstancesDoNotShareSearchChannel() {
        val a = SourceViewModel()
        val b = SourceViewModel()
        val hits = ArrayList<AbsXml?>()
        val sub = a.searchResult.flow.onEach { hits.add(it) }.launchIn(CoroutineScope(Dispatchers.Unconfined))

        val payload = AbsXml().apply { sourceKey = "另一个源" }
        b.searchResult.postValue(payload)

        assertTrue("跨实例投递不应当被主实例收到", hits.isEmpty())

        a.searchResult.postValue(payload)
        assertEquals("同一实例投递必须能收到", 1, hits.size)
        sub.cancel()
    }
}
