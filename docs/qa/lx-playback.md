# 洛雪音源协议与播放验收

基线为 `main` 的 `b0ce0d6`，测试分支为 `qa/lx-playback`。行为基准见 [播放策略](../audio-source-design.md)。

## 上游协议

- LX Music Desktop 的宿主暴露 `lx.EVENT_NAMES`、`lx.on/send/request`、`lx.utils` 和脚本元数据。`inited` 注册一次，`request` 接收 `{ source, action, info: { type, musicInfo } }`，可返回 Promise。HTTP 回调为 `(error, response, body)`，请求返回取消函数。MeloSnow 沿用 QuickJS 和既有的单线程回调处理。[Desktop 84b4638 协议实现](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/main/modules/userApi/renderer/preload.js)
- Desktop 对在线平台只列 `musicUrl`，对 `local` 另列 `lyric` 与 `pic`。MeloSnow 在显式声明这些能力时也允许在线平台歌词或封面动作。脚本没有声明 source map 时保留旧脚本兼容行为。显式空声明不会触发探测。
- Mobile 的 `toOldMusicInfo` 在交给脚本前将原生 ID、专辑 ID 和各音质条目展开。MeloSnow 按此构建平铺字段，保留补充字段与旧记录兼容。宿主只尝试不高于请求的音质。UI 报告协商档位，实际码率取决于媒体内容。[Mobile c7ea485 字段转换](https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/utils/index.ts)

## 杰翔聚合音源 2.4.9

从用户指定地址取得的源码为 85,122 字节，SHA-256 为 `8e090a6a712d35f93c59cae316137461970ed1ddf45a121a80cfb68f2b075e45`。本地检查头部名称与版本，并用 `node --check` 验证语法。QuickJS 探针只用合成 ID，并且只提供 JS 内存中的计时和 HTTP 失败回调。没有向 JS 提供进程、文件、网络或账号接口。脚本代码、请求地址、请求头和响应内容均不收入仓库。[脱敏测试日志](lx-offline-results.json)

| 标识 | MeloSnow 传入的关键字段 | 脚本声明的音质 | 断网动作结果 |
| --- | --- | --- | --- |
| `wy` | 原平台 `songmid` | 128k、320k、flac | `musicUrl` 已注册，模拟 HTTP 失败后拒绝 |
| `tx` | `songmid`、`strMediaMid`、数字 `songId` | 128k、320k、flac | 同上 |
| `kw` | 原平台 `songmid`、`songId` | 128k、320k | 同上 |
| `kg` | `hash`、`albumId`、`albumAudioId`、各档文件标识 | 128k、320k | 同上 |
| `mg` | `songmid` 与 `copyrightId` | 128k、320k、flac | 同上 |

脚本完成一次 `inited`，注册了 `request`，启动阶段没有调用模拟 HTTP。五个平台合计触发 46 次模拟请求，全部由内存中的错误回调处理。它没有声明 `lyric` 或 `pic`。探针用独立合成脚本验证了动作成功分支，也验证了语法错误会返回失败。探针未复刻 Android JNI、完整 `lx.utils` 或真实服务响应，无法据此确认线上音源可用。

## 实现与验证矩阵

| 场景 | 已有证据 | 待验证 |
| --- | --- | --- |
| 本地 JS 导入 | 本地阅读入口接入字节上限。JVM 覆盖 UTF-8 边界、拒绝超限及关闭流。 | Android 文件选择器与导入提示。 |
| URL 导入、更新 | 源码确认 URL 导入校验 HTTP 与大小。重复导入会分配新 ID，旧版要单独停用或删除。当前没有就地自动更新。 | 模拟下载端点的 Android UI 流程及内容更新提示。 |
| 初始化、名称、版本、能力 | 杰翔通过隔离探针。新增 JVM 回归覆盖没有声明、显式空声明和仅歌词声明。 | Android QuickJS 执行该脚本。 |
| 启用、停用、删除、排序 | 源码确认启用列表 ID 与顺序进入缓存标识，停用和删除会驱逐运行时。新增 Android 测试覆盖真实存储与解析器。 | Android 测试执行及 UI 操作。 |
| JS API 和 HTTP 回调 | 探针交付纯模拟回调。已有 JNI 用例以合成二进制响应验证回调形状、定时与缓冲区。 | JNI 用例执行及 URL 导入 HTTP 端点。 |
| 平台映射与音质 | 五个平台有平铺字段测试或各适配器夹具。已有低于请求的降档、逐档惰性重试及质量显示映射测试。 | 授权媒体的实际码率和 UI 显示。 |
| 多音源回退、超时、取消 | JVM 检查普通失败会继续、取消中止后续重试、线程中断保留、过期解析可重试。在 Android 新增测试以一个无效 URI 和两个后备脚本验证顺序。 | 真实 JNI 超时、断网与快速切歌。 |
| 语法和异常 | 探针语法错误退出非零，并验证拒绝 Promise。JVM 覆盖运行时工作线程在普通异常后仍可继续。 | Android 进程或 JNI 崩溃、死循环隔离。此次未触发原生崩溃。 |
| 缓存、请求头、导入新版 | JVM 覆盖 URL 协议限制、请求头过滤、媒体缓存键隔离和失败地址冷却。Android 新增测试用两个脚本版本核对解析结果与缓存键变化。 | 真机流重开、更新后实际取流。 |
| 本地优先、播放暂停、切歌、进度 | Android 新增测试生成八秒静音 PCM，通过应用现有解析器和 Media3 播放，包含暂停、seek、上一首与下一首。 | 设备运行、用户入口到真实 MediaSession、断点续播。 |
| 随机、循环及队列 | 新增 Android 测试检查队列增删和移动，以及随机与循环模式的设置。JVM 已覆盖队列顺序及恢复位置。 | 随机顺序、曲尾自动循环、服务重连和 UI 操作。 |
| 后台、锁屏、通知、耳机、蓝牙、焦点 | 仍使用 MeloX 原有 Media3 服务与系统控制。 | 连接设备后逐项测，含焦点抢占、耳机拔出及蓝牙切换。 |
| 网络切换、失效地址、稳定性 | JVM 验证失效链接拒绝和新地址可用。 | 使用模拟端点检查 Wi‑Fi/蜂窝切换、断网恢复、重复切歌和至少 30 分钟连续播放。 |
| 歌词进度联动 | 既有 JVM 测试覆盖时间信息、歌词解析及刷新边界。 | 用合成 LRC 和本地授权媒体验证高亮、拖动、歌词点击跳转与切歌清理。 |

## 正确使用路径

在独立测试安装中打开 **设置 → 音乐服务 → 第三方音源**，阅读并确认授权，打开第三方音源设置。选择 **添加音源**，从本地选择 `.js` 或输入可信脚本 URL。点击音源行可检查能力、调整顺序或删除。检查能力会运行初始化，部分脚本会自行发起 HTTP 请求。在对照播放策略的仅 LX 路径时，关闭「仅会员补源」。使用新版本时重新导入，确认新版后停用或删除旧版，以免旧版先匹配。生产账号和测试脚本使用不同安装或设备配置。

无 Android 设备时，可用独立 Python 环境安装 `quickjs==1.19.4`，随后运行 `timeout 15s python3 tools/qa/lx-offline-probe.py /path/to/source.js`。真机使用 `bash tools/device-smoke.sh ADB_SERIAL`，仅安装 `io.github.stdinin.melosnow.deviceqa` 及其测试 APK。先确认该测试安装没有真实账号和其他脚本。现有用例使用本地文件和拦截器，可在断网状态执行。

## 播放链路

1. 播放命令生成旧 `melox://song` 或通用 `melox://track`。Media3 解析器先读取本地或下载副本，再决定是否调用 LX。
2. 五平台的 LX 路径先校验授权与能力。以原平台 ID 优先，必要时进行保守跨平台匹配。脚本按启用顺序和不高于请求的音质依次尝试。普通错误可以回退，取消应停止请求。
3. 解析结果仅接受 HTTP(S)，拒绝携带用户信息的 URL。Media3 使用过滤后的展示类头，账号凭据及旧 Range 不随结果传递，分段读取由 Media3 建立。
4. 数据源在解析后建立缓存与连接。LX 的媒体键包含脚本、资源、音质、结果及允许的头，失效链接会清理解析缓存并进入短暂冷却。播放器继续使用现有服务处理队列、控制与通知。

## 修复提交与环境

- `2039fb6` 本地脚本先做字节限制再解码。
- `52cbcf6` 尊重显式空平台和动作，保留未声明的旧脚本。
- `9ab1a66` 补充 Android 解析器及 Media3 合成媒体测试。
- `7a2d9b1` 保存 QuickJS 断网探针和脱敏日志。

`bash build.sh prepare`、脚本语法和隔离探针已执行。两组新增 JVM 测试独立运行共 5 项通过。当前环境没有可用 ADB、已连接的真机或 Android 模拟器，设备测试未执行。完整 Android JVM 回归和仪器测试编译以分支 CI 为准。
