# AGENTS.md

本文件是**架构硬约束速查 + 交付前检查清单**，给所有在本仓库工作的 agent 与新人。
完整规范、决策理由与历史在 `skill/SKILL.md` 与 `skill/avbox-*-spec.md`；**冲突时以 `skill/` 为准**，
本文件只负责两件事：哪些做法会破坏结构、改完怎么验。

## 架构不变量（不可协商）

本仓库**没有单一线性层序** —— `api`、`player`、`sourcedata` 之间存在多向的合法依赖
（`api → player.usecase`、`api → server`、`player → sourcedata`、`sourcedata → api`）。
所以约束只能写成下面的**禁止清单**，别试图画一条"层线"去套。

1. **`base` 只放 `App`（Application 生命周期），不得依赖 `ui`**。
2. **`player.core` 是内核底座**：不得依赖 `player` 的任何兄弟包，也不得依赖 `api` / `server` /
   `ui` / `data`；确需共用能力时只允许更底层的 `util` / `bean`。
3. **`server` 只做协议与端口**：不得 import `api` / `base` / `player` / `sourcedata` / `catvod`；
   需要宿主能力一律走端口（`ServerQueryPorts` / `PlaybackPorts` / `ControlManager.onProxyPortReady`）。
4. **`data` 在依赖图底部**：只依赖 `bean` / `io` / `util` / `event`，不得依赖
   `api` / `base` / `server` / `player` / `sourcedata`。
4b. **`offline`（离线缓存引擎）只向下依赖**：允许依赖 `data` / `io` / `util` / `bean` / `sourcedata`，
   不得被 `data` / `player.core` / `server` 反向依赖（`player` 只允许用它的只读播放索引 `OfflinePlayback`）。

5. **Composable 只渲染**：不得 import `api` / `base` / `data` / `sourcedata` / `net`
   （`*ViewModel` 与 `AppBootstrap` 除外）—— 数据由 ViewModel 暴露为 state。
   门禁只判定 `@Composable` 文件；Activity 与 ViewModel 不在判定域（VM → Repository / ApiConfig
   是 MVVM 的正常方向），但「不在判定域」不等于「可以随便绕」——新增的 VM 直连网络封装属审查项。
6. **不得新增包级循环**：现有环只允许缩小，不允许扩大或新增。复核工具与口径见
   `skill/review/refactor-plan-20261025.md` §0（`pkg_cycles` 只看 import 行；含 FQN 全限定调用的环
   只能看 `scc_full`，两者结论不一致时以后者为准）。

## 单向数据流（UDF）

状态只在 ViewModel / 状态机里产生，UI 只读：

- **`MutableStateFlow` / `mutableStateOf` / `MutableSharedFlow` 必须 `private`**，对外只暴露
  `StateFlow` / `asSharedFlow()` 只读投影（`private set` 亦可）。`PlayerUiState` / `MusicPlayerState`
  这类状态容器是项目认可的形态，不受此限。
- **`ui/` 不得直写别人的状态**：`vm.editTarget.value = ...` 这类跨对象写值禁止；写本文件自有状态不算违规。
- **`ui/` 不得直接调度**：`scheduler.set*` / `mark*` 一律经 ViewModel 或控制器。
- **禁用 EventBus**（`EventBus.getDefault().post` / `@Subscribe`）。
- **禁用全局单槽**：`App.setVodInfo` / `App.getVodInfo` 这种全局可变量不得新增。
- 不加 `@Suppress("UNUSED_EXPRESSION")` 这类 revision hack；不用 `override var` 表达可变接口属性。

验法：`python .tools/udf_gate.py`（8 条规则，存量已全部归零，新增即 FAIL）。

## 交付前必跑

门禁脚本在本地 `.tools/` 目录（已 gitignore，不入库）：

```bash
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest   # 判读 BUILD SUCCESSFUL + 用例 0 失败
python .tools/ui_layer_gate.py      # Composable 穿透；基线只减不增（数字见 .tools/ui_layer_baseline.json）
python .tools/null_assert_gate.py   # 裸 !!；判定域已归零，新增即 FAIL
python .tools/udf_gate.py           # 单向数据流 8 条规则
python .tools/playstate_gate.py     # PlayState 单一真源
python .tools/i18n_gate.py          # ui 层硬闸门须 0 处
```

## 真机快速迭代（编译即安装并拉起）

日常改完代码想直接看效果，一条命令完成编译 + 安装 + 拉起：

```bash
.\gradlew.bat :app:installDebug
```

`app/build.gradle.kts` 把 `launchDebugApp` 挂成 `:app:installDebug` 的 finalizer：安装成功后自动从
`local.properties` 的 `sdk.dir` 取 adb，执行 `am start -n com.zpro.avbox/.ui.MainActivity`。
不需要手动敲 `adb install` / `am start`；该 finalizer 不挂 `:app:assembleDebug`，纯编译不会碰设备。

- 多个 adb 连接（USB + 无线同时在线）时，`launchDebugApp` 会自动从 `adb devices` 选一个设备
  （优先跳过 `_adb-tls-connect` 的 mDNS 条目），不用手动指定；想固定设备可设 `ANDROID_SERIAL`：

```powershell
$env:ANDROID_SERIAL="<adb devices 输出的序列号>"
.\gradlew.bat :app:installDebug
```

- 手机需开启「USB 调试」并授权本机；debug 包复用 release 签名，覆盖安装不会丢应用数据。
- 拉起后看日志：`adb logcat -c && adb logcat -s TVBox-runtime`。

**改了离线缓存（`offline/` 包、`OfflineMediaMerger`、`OfflineTaskManager`）额外必做**：
`MediaMuxer` 写坏不会报错，构建与单测**都发现不了**，必须真机确认产物可播。
不变量与判据见 `skill/avbox-mobile-ui-spec.md` §6.23，日志与症状对照见
`skill/avbox-offline-cache-troubleshooting.md`。

## 红线

- **小修改禁止跑测试**
- **禁止未经允许提交**（本地 commit 也不行，先问）
- **禁止未经允许操控用户的设备**
- **禁止未经允许跑 release 构建**
- **禁止硬编码本机绝对路径**（盘符、用户主目录、SDK 路径）—— 文档、代码、脚本一律用相对仓库根或环境变量。
- **debug 与正式版必须同一签名**（见 `skill/SKILL.md`「项目规则」）：`debug` 变体复用
  `signingConfigs.release`（`.key/app-release.jks`），**不得改回默认 debug key**。证书不同会让
  debug 包在已装正式版的设备上无法覆盖安装（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`），
  只能卸载重装 —— 而卸载会删光 `/data/data/<包名>/`（Room 库、KV、离线缓存、日志）。
  验证：`apksigner verify --print-certs` 比两个包的 SHA-256，一致才可覆盖。
- **改 `com.github.catvod.**` 前必须过 `javap -p -s` 符号守恒**：该包被动态 jar 按字节码访问，
  改签名会表现为“启动正常、点开某个源才崩”。细则见 `skill/avbox-kotlin-migration-spec.md` §3.2。
- **裁剪依赖前先读 `skill/avbox-mobile-ui-spec.md` §6.3**：动态加载的爬虫 jar 需要宿主提供。
  gson / okhttp / zxing，静态引用为 0 也不代表能删。
- **改离线缓存前先读 `skill/avbox-mobile-ui-spec.md` §6.23 的「关键不变量」**。其中三条由真机缺陷得出，
  违反会**静默**产出坏数据（构建与单测都发现不了）：
  ①MP4 转封装必须按 `extractor.sampleTrackIndex` **交错**写入 —— 按轨道逐条写会产出「有体积、不报错、
  打不开」的文件，`MediaMuxer` 不校验时间戳单调性；②产物必须回读自检（`OfflineMediaProbe`），
  **muxer 的返回值不是可信信号**；③`downloadedBytes` 必须节流落库（3s），只在暂停/完成写会让
  「大小/占用」全程不动而进度条照走（`live` 与 DB 是两条通道，别混用）。
