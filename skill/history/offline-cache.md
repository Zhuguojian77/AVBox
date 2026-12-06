# 离线缓存(应用内下载)实施记录

> 项目:AVBox(仓库根 = 本文件所在目录的上一级)
> 归档性质:**只增不改的过程记录**。现状规范见 `skill/avbox-mobile-ui-spec.md` §6.23;排障手册见 `skill/avbox-offline-cache-troubleshooting.md`。
> 时间:2026-12-04 单会话完成(规划 → 实现 → 自测 → 缺陷修复)。

## 1. 需求与范围决策

参考上游 `kertou/TVBox-mobile` 的「应用内离线缓存」,在本项目架构内重建(不移植 Java/XML)。开工前确认了 4 个分叉点:

| 决策点 | 结论 | 理由 |
|---|---|---|
| parse=1 的集数支持到哪 | **只做 JSON 解析接口**(ParseBean type 1/2/3,纯 HTTP) | 避开后台 WebView 的主线程依赖与 SSRF 风险;需嗅探的明确报错,不做"一直转圈" |
| 缓存与在线播放的关系 | **离线优先 + 独立离线播放页** | 复用同一套 `PlayContainer`,`progressKey` 一致 ⇒ 进度天然互通 |
| 缓存卡片点击去向 | **新开该剧缓存集数页** | 列表/详情分离,编辑态与单集操作都有位置 |
| 免责声明 / 仅 Wi-Fi | 两者都做,开关进播放设置页 | 与参考项目一致;声明是一次性门禁(KV) |

## 2. 实施顺序与落位

1. **数据层**(`data`):`OfflineEpisode` 实体 + DAO + `OfflineGroup` 聚合 + `OfflineRepository`;`AppDataBase` v2→v3、`MIGRATION_2_3`、库文件名 `tvbox.v4.db` 不变。
2. **引擎**(新包 `offline/`,14 文件):`OfflineStorage` / `OfflineContentSniff` / `OfflineHttp` / `OfflineProgressiveDownloader` / `OfflineHlsPlaylist`(纯解析)/ `OfflineHlsDownloader` / `OfflineMediaMerger` / `OfflineMediaProbe` / `OfflineTaskManager` / `OfflineService` / `OfflinePlayback` / `OfflineNetwork` / `OfflineNotice` / `OfflineFailure`。
3. **解析**(`sourcedata`):`OfflinePlayUrlResolver`,与 `PlayLoader` 同口径但不是同一条链路(独立线程池 + 限时)。
4. **播放接入**:`OfflinePlayback` 进程级只读索引 + `PlaybackStarter` 两处短路。
5. **UI**:`DetailDownloadSheet`、`OfflineSeriesActivity/Page/ViewModel`、`OfflinePage/Row/ViewModel`、`OfflinePlayerActivity`;`DetailHero` 加第四颗圆钮;`RecordsPage` 加第三分段。
6. **资源**:三语各 75 条 `offline_*` 文案 + `ic_tab_offline`。

**架构取舍(受 `AGENTS.md` 约束)**:`data` 不得依赖 `api`/`sourcedata`,所以引擎不能放 `data`;新开 `offline` 包,依赖方向 `offline → sourcedata → api`,`player → offline`,无人反向依赖 ⇒ 无新增环。原计划把"集数聚合"放引擎侧,后移到 `data/OfflineGroup`(纯函数、可单测、且 VM 需要它算卡片)。

## 3. 首轮自测结果

- `:app:assembleDebug` → BUILD SUCCESSFUL。
- `:app:testDebugUnitTest` → 1472 用例,1 失败 = `NestedMapDefaultValueTest.rawHashMapDefault_degradesInnerMapType`。
- **该失败与本功能无关**:整体 stash 后在干净 HEAD 上单独复跑,同样失败(KV 解码的内层 Map 降级行为)。已排除,未去动它。
- 新增 35 个用例全绿(HLS 解析改写、存储路径/清洗、分组聚合、本地 URI)。

## 4. 真机反馈与缺陷修复(同日第二次会话)

用户实测报三个问题,全部有独立根因:

### 4.1 「下载完的视频无法播放,文件夹里有 mp4,直接打开也放不了」

**根因**:`OfflineMediaMerger` 按轨道顺序逐条写 —— 先遍历视频轨写完所有帧,再遍历音频轨写完所有帧。`MediaMuxer` **不校验**样本表时间戳单调性,所以不报错、体积正常,但 stts/stsc/stco 全错 ⇒ 播放器打开即失败。

**修复**:
- 改为标准交错写法:先 `selectTrack` 全部音视频轨,再循环读 `extractor.sampleTrackIndex`,按 extractor 给的时间戳顺序写。
- 新增 `OfflineMediaProbe.inspect()`:产物必须能被 `MediaExtractor` 回读出至少一条可播轨道(视频轨还要求宽高 > 0)。`remuxToMp4` 在 stop 后回读,失败即删文件返回 false。
- 渐进式路径不再信任扩展名:原本 `.mp4` 直接标完成,但源站常把 TS/fMP4 伪装成 `.mp4`;现在一律先自检 → 能解析就复用原文件 → 否则转封装 → 都失败才 `CONTENT_INVALID`。
- **历史坏缓存自愈**:`recoverOnStart` 增加 `sanitizeDoneEpisodes`,对 `STATUS_DONE` 回读产物,坏了就删文件 + 打回 `WAITING` + 清空 `resolvedUrl`(旧解析地址多半已失效)。没有这一步,已写坏的缓存会永久卡在"已缓存"永不重下。

**教训**:`MediaMuxer` 的返回值不是可信信号。**平台 API 说"成功"不等于产物可用**,必须回读自检。这类问题单测覆盖不到(纯 android.media),只能靠真机 + 自检兜底。

### 4.2 「缓存列表页有实时进度,子列表页没有;头部占用数字和当前集已下载大小不动,但进度条在走」

**根因(两个叠加)**:
1. `downloadedBytes` **只在暂停/完成时落库**,下载途中库里恒为 0 ⇒ 所有读 DB 的"大小/占用"全程不动。
2. 子页 `publish()` 的大小与占用读 DB 字段,而进度条读 `live` 实时流 ⇒ 只有进度条在动。

**修复**:
- `OfflineTaskManager.publishLive` 增加节流落库(`LIVE_PERSIST_INTERVAL_MS = 3s`,只在 `DOWNLOADING` 状态写)。
- `OfflineSeriesViewModel` 新增 `liveBytes` / `liveTotal` / `merging`,大小与占用优先取实时值;状态文案增加「下载中 · 1.2 GB / 3.4 GB」与「正在合成 · x」。

### 4.3 「缓存列表页占用数字不对」

顺带发现重复计数:`OfflineGroup.totalBytes` 本身已包含未完成集的 `downloadedBytes`,卡片又加了一次 `bytesByGroup`。

**修复**:改为只加 live 相对库里的增量 `(live.downloadedBytes - db.downloadedBytes).coerceAtLeast(0)`。

### 4.4 同批修正的队列缺陷

- Wi-Fi 等待原本 `wifiPolls` 超限就 `break` ⇒ 队列放弃;改成持续 sleep 轮询,切回 Wi-Fi 自动继续。
- `failTask` 把条目退回 `WAITING` 并设 `retryAt` 时,调度循环已退出 ⇒ 任务永久停在"等待中"。补了延时 `kick()`。

## 5. 「日志找不到」的调查(同日第三次)

用户反馈在目录里找不到日志文件。调查结论:

- **位置问题**:日志在应用私有内部存储 `/data/data/com.zpro.avbox/files/preload_debug.log`,文件管理器进不去;`Android/data/` 与 `Download/` 里没有。只有 `adb run-as` 或 App 内导出能拿到。
- **真 bug**:`AppLog.e(tag, msg, tr)` 与 `AppLog.d(tag, msg)` 只把 `msg`(不带 tag)传给 `fileLog`,而 `fileLog` 按消息前缀匹配白名单 ⇒ **所有带 tag 的 ERROR/DEBUG 行被静默丢弃**。用户即便拿到文件也会发现"只有 INFO 没有 ERROR"。
  - 修复:`e(tag,...)` / `d(tag,...)` 把 tag 拼进落盘消息。
- **新增 `DebugLogExporter`**:设置 → 我的 → 关于分组 →「导出调试日志」,复制到 `Android/data/<包名>/files/logs/avbox-debug.log` 并拉起系统分享面板;同时给 `file_paths.xml` 补 `external-files-path`(否则 FileProvider 会抛异常)。
- 离线日志前缀统一为 `echo-offline-*` 并加入 `FILE_LOG_PREFIXES`(否则只进 logcat)。

## 6. 遗留与待验

- **真机走查未完成**:合并修复后的产物可播性、离线优先命中、进度互通、降级(分片模式)可播、Wi-Fi 门禁、杀进程后续传。
- **平台容器边界**:`MediaMuxer` 不支持的容器(部分 flv)会降级到分片模式;这类源的实际播放表现待验。
- **`OfflineTaskManager` 855 行**,超 `avbox-code-review-spec.md` 的 500 行硬阈值。当前按"调度 + 状态机 + 进度广播"单一职责聚合,暂未拆分;若继续增长应按「队列调度 / 单集流水线 / 进度与事件」三段拆。
- **`OfflineRow` 与 `HistoryRow` 的排版参数重复**:刻意复制而非重构(降低改 `HistoryRow` 的回归风险),代价是改口径要同时改两处。

## 7. 构建签名：debug 与正式版统一（2026-12-06）

**现象**:「debug 包不能覆盖安装,卸载原版再装数据全丢」。

**取证**(`apksigner verify --print-certs` 逐包比对):

| 包 | 证书 DN | SHA-256 |
|---|---|---|
| 旧 debug | `CN=Android Debug`(`~/.android/debug.keystore`) | `7393be87…` |
| release 1.3.2 | `CN=zgj`(`.key/app-release.jks`) | `9812a358…` |

两包 `applicationId`、`versionCode=35` 完全相同,**唯一冲突项是签名** ⇒ 系统拒绝覆盖安装
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`)。卸载会连带删除 `/data/data/com.zpro.avbox/` ——
`tvbox.v4.db`、MMKV/KV、`files/offline/` 离线缓存、`preload_debug.log` 全在里面,不可逆。
`android:allowBackup="true"` 救不了:它只服务换机迁移与系统备份恢复,且恢复同样要求证书匹配。

**根因**:`app/build.gradle.kts` 原本只给 `release` 指定 `signingConfig`,`debug` 走 AGP 自动生成的
debug key ⇒ 两个变体天然不同证书。

**修复**:`debug` 变体复用 release 证书(证书文件缺失时自动回落默认 debug key,CI 无 `.key` 也不会失败):

```kotlin
debug {
    isMinifyEnabled = false
    signingConfigs.findByName("release")?.let { signingConfig = it }
}
```

修复后重新验签,debug 包 SHA-256 = `9812a358…`,与 release 一致,可互相覆盖安装。

**副作用(已登记)**:debug 包从此也由 `.key/app-release.jks` 签名,即任何拿到仓库的人都能签出
与官方包同签名的 APK。`.key/` 与 `gradle.properties` 里的 `RELEASE_*` 明文口令本就在仓库内
(见 `SKILL.md`「项目规则」:禁止排除 `.key`),此风险为既有状态,不因本次改动新增;
若要收紧,应整体把口令迁到 `local.properties`/环境变量并同步改 CI secret。
