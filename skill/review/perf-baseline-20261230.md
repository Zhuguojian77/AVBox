# AVBox Phase 0 性能基线（2026-12-30）

> 本次采集未改动任何业务代码。采样设备与包：
> - 设备：23127PN0CC（Xiaomi），Android SDK 37，物理分辨率 1200x2670，刷新率 120Hz，Wi-Fi 连接。
> - 安装包：仓库现有 DEBUG 构建 app/build/outputs/apk/debug/AVBox_debug.apk（1.3.6，debug 签名与 release 一致；采集完成后设备已恢复为原 release 包，应用数据保留）。
> - 说明：debug 构建未开 R8（isMinifyEnabled=false）且有 StrictMode 与 echo-* 文件日志，绝对数值与 release 不可直接对比，**只用于同一构建下的前后对比**。
> - 原始日志在本机临时目录 avbox_phase0/，未入库（含用户配置/源信息）。

## 1. 冷启动（10 次，均为 COLD）

命令：每次 adb shell am force-stop com.zpro.avbox → adb logcat -c → adb shell am start -W -n com.zpro.avbox/.ui.MainActivity → 等 8s 抓 TVBox-runtime/StrictMode 日志、meminfo、gfxinfo。

| 指标 | 中位 | 最小 | 最大 |
|---|---|---|---|
| am start -W TotalTime | 1333 ms | 1196 | 1435 |
| kvInit → onCreateDone（App.onCreate 主线程同步段） | 66 ms | 63 | 84 |
| kvInit → MainActivity.onResume | 151 ms | 147 | 168 |
| kvInit → onWindowFocusChanged | 1234 ms | 1061 | 1407 |
| kvInit → echo--sort-loadHome（配置/启动就绪后发起首页排序） | 1544 ms | 1355 | 1734 |
| 排序请求耗时（sort-loadHome → sort-result，n=9） | 1089 ms | 788 | 1649 |
| kvInit → sort-result（首页内容门禁解除） | 2586 ms | 2225 | 3361 |
| kvInit → 最后一个分区首屏 list-result（7 个分区） | 3442 ms | 3121 | 4255 |
| sort-result → 全部分区完成（7 个） | 881 ms | 826 | 941 |
| 冷启首屏失败 | 1/10（爬虫源返回空 JSON，sort-retry 后 sort-failed） | | |
| 冷启 StrictMode violation | 0 | | |

- 启动各步 echo-boot 实测（run1）：kvInit 3ms、installStrictMode 0ms、bootGuard 2ms、initParams 2ms、httpClients 14ms（DoH build 43ms 在 Boot 线程异步）、epgUtil 1ms（加载 109ms 在单线程后台）、controlManager 0ms、appDataManager 2ms、autoSize 1ms、quickJSLoader 2ms、vodImages 1ms、onCreateDone 1ms。
  → **修正原方案假设：App.onCreate 主线程同步段只有 ~66ms；把 QuickJSLoader/HttpClients 移出主线程收益很小，不应作为高优先级。**
- 首页门禁：sortsLoaded + rec 就绪在 sort-result 时（约冷启后 2.6s），用户在此之前一直看骨架/loading。
- 后台工作：8s 窗口内 echo-warm-spider load 3–5 次，12s 探索轮里观察到 1 次 10s 超时（AiNewGuanYing），队列向后续源继续；echo-offline-task: network -> wifi 每轮 1 次（12s 探索轮看到 5 次，约每 3s 一次）。两者都在主路径之外，但持续占网络/DB。

### 内存与帧（冷启后 8s）

- TOTAL PSS 中位 **357,363 KB（~349 MB）**（min 299,312 / max 363,157，n=10）。
- run1 明细：Graphics 104,476 KB，EGL mtrack 93,004 KB，Code 97,008 KB，Java Heap 58,692 KB，Native Heap 32,808 KB。
- 日志显示 MainActivity.onResume 后约 2s 触发 prewarm kernel（MainActivity.kt:16,38；日志 echo-p2 prewarm kernel / echo-frameRate matching OFF），与 ~93MB EGL mtrack 同期出现；KERNEL_PREWARM 默认 true（util/KVKeys.kt:33-34）。
- gfxinfo（进程自启动累计）：frames 213–367，janky 帧 6–13（中位 8 帧），janky 比例 2.05%–4.53%（中位约 2.87%），90th 30–69ms，99th 750–900ms。

## 2. 详情页（单点样本，源相关）

1) 剧集详情首次打开（AiNewHuBan，body 576,045 字节）：
- echo-detail-open 17:06:26.944 → detail-body 17:06:33.875（**6.93s**）→ page=Ready 17:06:34.121（**7.18s**）。
- 同一时刻 echo-detail-switch-search：按 picked=5 个源发起搜索（all=99，excluded=86）；随后 5 个候选探测**严格串行**（Semaphore(1)）：
  - probe1 27.199→29.930（2.73s）；probe2 29.984→37.690（7.71s）；probe3 37.748→43.493（5.74s）；probe4 43.583→51.000（7.42s）；probe5 于 51.026 发出，尚未完成时日志窗口已到 15s；4 个完成已累计约 24s，5 个全部完成约 30s+。
  - 探测响应体 141KB / 576KB / 334KB / 365KB…：每个都解析全文只为判断 series 非空，并写入 KV 详情缓存。
- 日志同时出现来自第三方爬虫 jar（com.github.catvod.spider.merge.*）的 StrictMode LeakedClosableViolation：response.body().close() 未调用（okhttp RealConnectionPool 报告）。

2) 同一片在进程被杀重启后重新打开（新进程 12134）：
- detail-open 17:09:29.187 → detail-cache: hit（KV 命中，576KB）17:09:29.190（+3ms）→ page=Ready 17:09:29.510（**+323ms**）。
- 即便全部命中缓存，仍再次触发 switch-search(1) + probe-send 6 次（8s 窗口内，均 cache hit，约 120ms/个）——无效工作只是从网络耗时变成了解析/排队耗时。

3) 电影详情首次打开（7,717 字节 body）：open 17:11:17.373 → body 17:11:20.994（3.62s）→ Ready 17:11:21.123（**3.75s**）。

## 3. 起播（关键发现：长剧集点播放会把进程打崩）

### 3.1 P0 缺陷：PlaybackActivity 启动 Bundle 超过 Binder 事务上限（可稳定复现 2/2）

- 现象：在剧集详情（梦响年代，5 条线路×多集）点击「播放」，App 进程被杀并重启回到 SearchActivity，**播放没有启动**。
- 两次复现的系统日志：
  - `W/BaseBundleMonitorImpl: Large Bundle: length=584956`
  - `W/libbinder.Binder: Large data transaction of 585352 bytes`
  - `W/ActivityManager: system sent binder code 55 ... got error -2147483646`
  - `W/ClientLifecycleManager: android.os.TransactionTooLargeException: data parcel size 588660 bytes`
  - `I/Zygote: Process 9253 exited due to signal 9 (Killed)`；旧进程死亡 → 新进程为 PlaybackActivity 启动后短时间内也死亡 → 系统重启 SearchActivity。
- 代码根因：playback 入口把整个 VodInfo（Serializable）作为 Intent extra 传递。
  - 证据：ui/DetailActivity.kt:309（PlaybackActivity.start(this, info, ...)）、ui/PlaybackActivity.kt:72-86（putExtra(EXTRA_VOD, vod)）、ui/PlaybackActivity.kt:53（EXTRA_VOD）。
- 影响：集数/线路多的剧集非常容易触发；属于**功能可用性 P0**，优先级高于所有性能项。
- 修复方向（后续实施，不在 Phase 0 做）：Intent 只带主键（sourceKey/vodId/flag/playIndex/progressKey/entry），目标页从进程内快照/小体积持久化（或已有 DetailSnapshotCache/文件）取 VodInfo；或启动前把 VodInfo 写到进程内共享缓存 + 版本 token。需要保留小窗交接、历史续播、离线入口等语义并补单测。

### 3.2 电影（小 body）正常起播时间线（1 次样本）

- 点播放≈17:11:34.93；PlaybackActivity.onResume 35.010；源解析 echo--getPlay 35.006 → echo-goPlayUrl 40.986（**6.04s**，受源站/网盘解析耗时主导）→ echo-setDataSource 41.000（+14ms）→ firstFrame=true 44.817（**setDataSource→首帧 3.82s**，含起播缓冲/解码器初始化，codec init 45.039）→ 首个 progress-tick 45.382。**点播放→首帧 ≈ 9.87s**。
- 进入 PlaybackActivity 同样重复触发 switch-search(1) + probe-send(5)（均命中详情缓存，6 次 cache hit）。
- 播放中 echo-progress-tick 间隔约 0.20–0.67s（ProgressTickDelay 对齐整秒，下限 200ms）；每个 tick 写 3 个 Compose state。
- 播放态内存：**TOTAL PSS 605,780 KB（~592 MB）**，其中 Java Heap 204,248 KB、Graphics 110,624 KB、Native Heap 44,136 KB（debug 包 + largeHeap=true；包含此前详情探测/600KB 响应与 150s 缓冲目标的影响）。

## 4. 对比原方案的修正

- A3（主线程瘦身）实测 onCreate 仅 66ms → **降级/削弱**；Baseline Profile 仍可作为独立优化，但收益按实测再评估。
- B1（详情无条件全网搜索+串行探测）被真机数据证实且更严重：5 个源 30s+ 串行探测，每次打开/回到播放页都重复触发。
- B2（详情快照/缓存）被证实：KV 响应缓存跨进程命中仅 323ms（vs 首次 7.18s）；快照内存层的"零等待"仍需后续测同进程重进。
- C4/资源：首页态 349MB、播放态 592MB、EGL mtrack ~93MB，且 prewarm 默认开启；150s 缓冲目标与内存需实测上限。
- 新增 F0（P0）：PlaybackActivity Intent 传入整个 VodInfo → TransactionTooLargeException，长剧集无法起播。
- 新增观察：第三方爬虫 jar 存在 OkHttp response 未 close 的 StrictMode 泄漏；net capabilities 回调会触发全表 offline DB 读取；warm spider 队列在后台持续加载最多 10 个源（含 10s 超时）。
