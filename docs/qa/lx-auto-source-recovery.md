# 洛雪音源自动换源与播放恢复

开发基线为 MeloSnow `main` 的 `9051da2`。代码分支为 `feat/lx-auto-source-recovery`。

## 对照 LX Music

- LX Mobile 会在音乐资源解析失败后按候选平台继续尝试，用各平台自己的歌曲 ID 和支持的音质。刷新时跳过旧地址缓存。收到播放错误后先保留当前进度，最多重新打开两次。持续加载还有独立的超时处理。[在线解析](https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/core/music/utils.ts) · [播放事件](https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/core/init/player/playerEvent.ts)
- LX Desktop 同样使用有限次地址刷新，并在恢复后重新定位到原进度。MeloSnow 沿用本身的 Media3 缓冲检测，从记录位置重新打开当前队列条目。[错误处理](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/renderer/core/useApp/usePlayer/usePlayEvent.ts) · [进度处理](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/renderer/core/useApp/usePlayer/usePlayProgress.ts)
- LX 宿主通过 `lx.on` 接收 `{source, action, info: {type, musicInfo}}`。MeloSnow 继续使用现有 QuickJS 宿主、能力声明、平台 ID 校验和音质协商。[脚本宿主](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/main/modules/userApi/renderer/preload.js)

## MeloSnow 行为

1. 仍按本地资源、已启用的洛雪音源、原生音源、原有补源链的顺序解析。保留杰翔的优先级、用户音源顺序、第三方授权、仅会员补源、地区及版权判断和原有补源策略。
2. 洛雪选出的流失效或持续缓冲时，先重新解析并排除本次失败的地址。脚本可返回新地址。继续失败时，本次队列条目跳过已导致故障的脚本，再按原顺序尝试其余可用音源。一次播放条目最多自动恢复两次。
3. 同一首歌在队列中的不同条目独立。重新准备时沿用当前队列、曲目索引和播放位置。暂停、切歌或更换播放器会阻止已排队的旧恢复动作。播放恢复限制与预取、下载、分析缓存分开。
4. 加载监测为正在解析的洛雪请求预留约 45 秒窗口。超过窗口时停止这次加载。短暂缓冲仍走现有的 Media3 机制，重开时继续使用原有媒体请求头白名单和字节缓存隔离。

## 测试边界

- 5 项 JVM 专项用例覆盖地址刷新、两次上限、队列隔离、旧解析结果和解析等待上限。
- 使用两个可运行的合成 LX 脚本、真实 QuickJS 和回环 HTTP 验证 Kotlin 恢复状态。覆盖连续两次 HTTP 410、返回部分内容后挂起、换源后从 2 秒位置请求剩余 WAV 数据并收到 HTTP 206。这个测试没有启动 Android 播放器。
- 用户提供的杰翔脚本离线初始化成功。五个平台在 46 次模拟 HTTP 失败回调后均正常拒绝动作。脚本使用本地副本，未进行第三方服务的在线取流。
- Android Instrumentation 用例使用多个导入脚本、测试拦截器及合成 WAV，覆盖实际 Media3 失效地址、换源、进度和下一首路径。需要连接 Android 设备执行。
