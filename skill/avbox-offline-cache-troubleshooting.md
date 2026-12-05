# AVBox 离线缓存:排障与自查手册

> 项目:AVBox(仓库根 = 本文件所在目录的上一级)
> 配套:规范在 `skill/avbox-mobile-ui-spec.md` §6.23(不变量与限制)、§4.2(界面);本文只讲**怎么取日志、怎么判读、怎么自查**。
> 状态:2026-12-04 首次落地后的**现状手册**,随实现更新。

## 0. 一句话

四个症状几乎覆盖全部现场问题:**「进度条一开始就 100% 或百分比不动」= 总长未知却拿已下载冒充总量**、**「下完了放不了」= 用了平台 `MediaExtractor` 判容器(把能播的判死)或旧版合成写坏**、**「集数页看不到进度」= UI 读了 DB 而不是 live**、**「目录里有 mp4 却打不开」= 扩展名被源站骗了**。下面对应给出判据。

> 2026-12-05 起**不再做 MP4 合成**:HLS 产物 = `index.m3u8` + `parts/`(直接可播),
> 直链产物 = `source.<真实容器>`。日志里的 `muxed samples` / `verify failed` / `hls merge fallback`
> 只会出现在旧版缓存上。

## 1. 日志在哪(先解决"找不到")

### 1.1 三个常见误解

| 误解 | 事实 |
|---|---|
| 「日志在 `Download/` 或 `Android/data/` 里」 | **不在**。源文件在**应用私有内部存储** `/data/data/com.zpro.avbox/files/preload_debug.log`,未 root 的文件管理器进不去 |
| 「release 包也有」 | **没有**。`AppLog.i`/`d` 在 `BuildConfig.DEBUG == false` 时直接 return;只有 `AppLog.e` 会输出 |
| 「按 `-s OfflineTask` 能过滤」 | **过滤不到**。TAG 恒为 `TVBox-runtime`,业务名前缀在**消息内容**里 |

### 1.2 三种取法

**A. App 内一键导出(推荐,无需 adb)**

设置 → 我的 → 关于分组 →「导出调试日志」:
- 复制到可浏览路径 `Android/data/com.zpro.avbox/files/logs/avbox-debug.log`(含 `.1` 轮转文件,按时间序合并)
- 同时拉起系统分享面板,可直接发微信/存文件管理器
- 无日志时提示「暂无日志(仅 debug 包会记录)」

**B. adb 直读私有目录(debug 包)**

```bash
# 只要当前文件
adb exec-out run-as com.zpro.avbox cat files/preload_debug.log > offline.log

# 连轮转文件一起(旧 → 新)
adb exec-out run-as com.zpro.avbox sh -c "cat files/preload_debug.log.1 files/preload_debug.log" > offline.log
```

**C. logcat 实时(最直接)**

```bash
adb logcat -c                                  # 先清
# —— 操作 App 复现 ——
adb logcat -d -s TVBox-runtime | grep echo-offline
```

Windows PowerShell 下把 `grep` 换成 `Select-String "echo-offline"`。

> ⚠️ 文件上限 **8 MB**,超出轮转成 `preload_debug.log.1`(更旧的被覆盖)。复现完尽快取。

### 1.3 日志白名单机制(改日志前必读)

`AppLog.fileLog()` 按**消息前缀**是否命中 `FILE_LOG_PREFIXES` 决定落盘:
- `AppLog.i("echo-offline-task: ...")` —— 整串带前缀,**能落盘**
- `AppLog.e(tag, msg, tr)` / `AppLog.d(tag, msg)` —— 2026-12-04 前只把 `msg` 传给 `fileLog`,**全部被丢弃**(表现为"文件里只有 INFO 没有 ERROR")。**已修**:现在会把 `tag` 拼进落盘消息。
- 新增日志前缀必须加进 `FILE_LOG_PREFIXES`,否则只进 logcat 不进文件。

## 2. 日志前缀地图

| 前缀 | 来源 | 什么时候出现 |
|---|---|---|
| `echo-offline-task` | `OfflineTaskManager` | 队列与状态机:**主要看这个** |
| `echo-offline-hls` | `OfflineHlsDownloader` | HLS 分片/播放列表刷新 |
| `echo-offline-prog` | `OfflineProgressiveDownloader` | 直链下载读写 |
| `echo-offline-http` | `OfflineHttp` | 拉播放列表/文本失败 |
| `echo-offline-merge` | `OfflineMediaMerger` | 转封装(含 `muxed samples=` 与 `verify failed`) |
| `echo-offline-resolve` | `OfflinePlayUrlResolver` | 地址解析异常堆栈 |
| `echo-offline-play` | `PlaybackStarter` | **离线优先命中**:`hit local file <path>` |
| `echo-offline-service` / `-store` / `-play` | 服务 / 存储 / 播放索引 | 前台服务、锁、目录创建、快照异常 |

## 3. 一条正常下载应该长什么样

```
echo-offline-task: enqueue count=3 first=第1集
echo-offline-task: resolve start id=12 第1集
echo-offline-task: resolve ok id=12 url=https://.../index.m3u8
echo-offline-task: download start id=12 type=hls dir=/.../offline/V123_剧名/线路A/001_第1集
echo-offline-hls: ... (分片进度,节流)
echo-offline-task: done id=12 bytes=456789012 file=/.../001_第1集/index.m3u8
```

直链则形如:

```
echo-offline-task: download start id=13 type=progressive dir=...
echo-offline-task: rename source.mp4 -> source.ts
echo-offline-task: done id=13 bytes=... file=/.../source.ts
```

**判读要点**:
- `type=hls` 还是 `progressive` —— 决定后面看哪组日志
- `done ... file=` 的结尾:HLS 应为 `index.m3u8`,直链应为 `source.<真实容器>`;**出现 `index.mp4` 说明是旧版合成产物**(新版本不会再产生)
- `rename source.x -> source.y` 出现 = 源站扩展名与实际容器不符,已经按真实容器改名(正常行为)

## 4. 症状 → 判据 → 处置

### 4.1 下完了放不了(最高优先级)

**先看这行,它能一眼区分「下载坏了」和「播放路径坏了」**:

```
echo-exo-player-error: code=ERROR_CODE_IO_FILE_NOT_FOUND ... ENOENT
```

| 日志 | 含义 | 处置 |
|---|---|---|
| `done` 正常 + 播放立刻 `IO_FILE_NOT_FOUND` / `ENOENT` | **不是下载问题**,是本地 URI 编码错(中文路径被编成 `ç%8C%AB` 这类混合体) | 2026-12-05 已修(`OfflinePlayback.normalizeFileUri` 改按字节值编码) |
| `echo-offline-play:` 打印的路径里出现 `ç` `å` 等字符 | 编码 bug 复现 | 正常应全是 `%XX`,不应夹裸的非 ASCII 字符 |
| 播放报 `UnrecognizedInputFormatException` + **列出全部解封装器**(含 Jpeg/Png/Bmp)都读不了,但体积与集名完全对得上,且 `head=` 以 `69 73 6F 6D`(`isom`)开头 | **缺头残片**:续传从错误偏移开始写,MP4 开头的 `ftyp` box 被吃掉了 | 2026-12-05 已修(`isResumablePrefix` + `totalFromRangeStart`);重下即可 |
| 同上但 `head=` 以 `1F 8B` 开头 | 磁盘上是 **gzip 压缩流** | 2026-12-05 已加 `expandGzipIfNeeded`;日志出现 `expanded gzip id=N bytes=` 即命中 |
| `content unusable` + `head=` 是其它值 | 既不是已知容器也不是 gzip | **把 `head=` 那串十六进制发出来**;它才是真格式 |
| `done` 且 `file=` 结尾不是 `.mp4`/`.m3u8`/`source.*` | 产物落错位置 | 查 `episodeDir` 计算 |
| `rename source.bin -> source.mp4` 后 `done` | 下载完成后按真实容器改名 | 正常 |
| `content unusable ... unsupported container:` | 下载到的是 media3 不支持的容器(如 `ps`/`avi`) | 换线路 |
| `bad cache reset ... file=.../index.mp4` | 旧版合成产物被取样自检判坏 | 已自动删文件重下,重下后产物是分片模式 |

> **定位 `head=` 的姿势**:把它按 8 字节一组看首 4 字节。`00 00 00 xx 66 74 79 70`=mp4;
> `47 ...`(每 188 字节一个 47)=ts;`1A 45 DF A3`=mkv;`1F 8B`=gzip;`00 00 01 BA`=ps。

### 4.1b 「文件总体积」不显示 / 进度条不读条

**先看这行**(2026-12-05 起每次响应都会打印):

```
echo-offline-prog: resp code=200 reqFrom=0 range=bytes 0-164072514/164072515 contentLength=-1 total=-1
```

| 判据 | 含义 | 处置 |
|---|---|---|
| `range=` 里有 `/总长` 但 `total=-1` | 状态码是 200 时丢掉了 `Content-Range` 的总长 | 2026-12-05 已修:200 与 206 都取 `Content-Range` |
| `range=-` 且 `contentLength=-1` | 源站完全不提供总长(chunked,网盘本地代理常见) | **不再显示体积**,进度条走不确定态;这是源限制,其他播放器同样拿不到 |
| `range=` 起点 ≠ `reqFrom` | 服务端没按 Range 给数据 | 已自动 `restart`(日志 `range start mismatch`) |

> 下载中只显示「已下载大小」,不显示 `已下载 / 总量`(网盘源给不出总长,同一行文案会时有时无)。
> 进度由进度条表达,HLS 走分片计数,直链走 `已下载/总长`。
> ⚠️ 不要再用「先发 `Range: bytes=0-0` 探测」的老办法:那会打乱有状态本地代理的游标。

### 4.2 暂停后继续,进度归零重下

判据:日志里 `pause id=N` 之后又出现 `resolve start id=N` → `download start id=N`,且
`echo-offline-hls: resume reuse=` 显示的复用分片数明显小于总分片数。

- HLS:已存在且非垃圾头的分片会被跳过(2026-12-05 起会打印 `resume reuse=X/Y bytes=N`)。
- 直链:下载中固定写 `source.bin`(与 URL 后缀无关),完成后改名;`adopt existing` 日志说明
  上次已改名的产物被认回来继续用。
- `drop unusable prefix bytes=N` = 已落盘的部分**文件头不可识别**,不许续传,已删掉从 0 重下
  (正常保护,不是故障)。若这行伴随 `bytes=` 很大(如 86MB),说明上一轮产物就缺头了。

### 4.2b 下完了又被自动删掉、从头重下(死循环)

判据:同一 id 反复出现 `content unusable` / `bad cache reset` → `retry N` → `download start`,
体积始终相同、`head` 始终同值。

- **这是同一个坏产物在循环**:下载环节有固定缺陷(历史两次:丢 16 字节的头、续传错位)。
  先按 §4.1 的 `head=` 表定位是哪种坏,修根因。
- 2026-12-05 起自检带熔断:同一集连判 2 次坏就转 `FAILED` 停下,日志
  `sanitize give up id=N strikes=`,不再无限重下。看到这行说明该集需要换线路。

### 4.3 进度条一开始就 100%,或整个下载过程都是 100%

判据:服务器用 chunked / gzip 回包,`contentLength() == -1`,而下载器把「已写入」当成总字节上报。

- 已修:`OfflineProgressiveDownloader` 总长未知时上报 `0`;`OfflineHttp.buildRequest` 强制
  `Accept-Encoding: identity` 拿到原始字节与 `Content-Length`。
- UI 侧:总长为 0 时 `OfflineEpisodeRow.indeterminate = true`,画不确定进度条且不显示百分比。
- 复现时先查日志里是否有 `echo-offline-prog: download failed` / 响应头异常。

### 4.3 进度条在动,但"已下载大小 / 占用"不动

判据:日志里 `download start` 之后**没有**周期性的库更新(节流 3s),而进度条在动。

- 本条已修(`LIVE_PERSIST_INTERVAL_MS = 3s`)。若复现,检查 `persistLiveBytes` 是否因状态不是 `DOWNLOADING` 被早退。
- UI 侧判据:集数页大小必须读 `OfflineEpisodeRow.liveBytes`(**不是** `episode.downloadedBytes`)。

### 4.4 缓存列表页有进度,子列表页没有

- 子页 `OfflineSeriesViewModel.publish()` 必须同时订阅 `OfflineTaskManager.live` **和** 仓库 Flow;只订阅仓库 = 看不到实时值。
- 卡片占用翻倍 → 检查是否把 `group.totalBytes`(已含未完成集字节)又叠加了一遍 live 总量。

### 4.5 点了没反应 / 一直等

| 现象 | 判据 | 原因 |
|---|---|---|
| 无任何 `enqueue` 行 | 门禁拦截 | 仅 Wi-Fi 且非 Wi-Fi → Toast 提示,不入队 |
| 有 `enqueue` 无 `resolve start` | 队列被 `pausedAll` 卡住 | 清掉全局暂停(入队本身会清,除非并发) |
| `resolve failed reason=SNIFF_UNSUPPORTED` | 该集需要网页嗅探 | **明确不支持**,不是 bug |
| `resolve failed reason=PARSE_UNAVAILABLE` | 未配置解析接口 | 到设置里配解析 |
| `download start` 后无进展 | 分片下载卡住 | 查 `echo-offline-hls`;401/404 会自动重解析(上限 3 次) |
| 反复 `retry N failure=` 达 3 次 | 自动重试耗尽 → `FAILED` | 看 `reason=` 定位 |

### 4.6 离线优先没生效(断网仍尝试联网)

判据:播放时**没有** `echo-offline-play: hit local file`。

- 索引未加载:确认 App 启动时 `OfflinePlayback.startObserving()` 跑过(`echo-offline-play` 之外的异常会打到 `-play` 前缀)。
- key 不匹配:索引 key = `sourceKey|vodId|flag|episodeIndex`,与库里的 `flag` 必须完全一致(线路改名会导致不命中)。
- 文件被删:索引构建时用 `File.exists()` 过滤,文件没了就不命中。

## 5. 自查清单(改这块代码后必跑)

1. `:app:assembleDebug` 与 `:app:testDebugUnitTest` —— 离线相关单测:`OfflineHlsPlaylistTest`(解析/改写/拒绝项)、`OfflineStorageTest`(路径/清洗/大小格式化)、`OfflineContentSniffTest`(容器字节头识别)、`OfflineGroupTest`(聚合)、`OfflinePlaybackUriTest`(本地路径判定与 URI 转义)。
2. 纯逻辑必须无 android 依赖(样板 `data/FollowDaysTest`);`OfflineHlsPlaylist`、`OfflineStorage.sanitize/episodeRelativePath/formatSizeText`、`OfflineContentSniff` 的字节判定、`OfflineGroup`、`OfflinePlayback.isLocalPath/toPlayableUri` 均满足。
3. 改了 `OfflineContentSniff` 的容器判定 → 补 `OfflineContentSniffTest` 用例(每种容器一个头样本)。
4. 改了落库时机 → 验证「下载中数字会动」+「退出重进进度保留」。
5. 改了 UI 数据源 → 同时验证卡片页与集数页两个入口。
6. 改了下载产物形态 → **必须真机确认产物能播**(单测覆盖不到 `MediaExtractor`/播放器行为)。

## 6. 已知限制(不是 bug)

- **需要网页嗅探的集数不支持缓存**(`SNIFF_UNSUPPORTED`);只支持 JSON 解析接口(type 1/2/3)。
- **直播流**(无 `#EXT-X-ENDLIST`)、`#EXT-X-BYTERANGE`、`SAMPLE-AES`/DRM 明确拒绝。
- **边下边播不做**:下载中的集不参与播放。
- **不提供** 1DM/外部下载器入口、磁力/迅雷缓存、TMDb 集缩略图下载。
- **PLY/PS、AVI 等 media3 不支持的容器**会判 `CONTENT_INVALID`(下载完也放不了,不如早报错)。
