# 洛雪音源自动换源与播放恢复

开发基线为 MeloSnow `main` 的 `39328f6`（已整合 PR #8 播放稳定性与 PR #12 运行时协议对齐）。修复分支为 `fix/lx-auto-source-recovery`。

## 对照 LX Music

- LX Mobile 会在音乐资源解析失败后按候选平台继续尝试，用各平台自己的歌曲 ID 和支持的音质。刷新时跳过旧地址缓存。收到播放错误后先保留当前进度，最多重新打开两次。持续加载还有独立的超时处理。[在线解析](https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/core/music/utils.ts) · [播放事件](https://github.com/lyswhut/lx-music-mobile/blob/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/core/init/player/playerEvent.ts)
- LX Desktop 同样使用有限次地址刷新，并在恢复后重新定位到原进度。MeloSnow 沿用本身的 Media3 缓冲检测，从记录位置重新打开当前队列条目。[错误处理](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/renderer/core/useApp/usePlayer/usePlayEvent.ts) · [进度处理](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/renderer/core/useApp/usePlayer/usePlayProgress.ts)
- LX 宿主通过 `lx.on` 接收 `{source, action, info: {type, musicInfo}}`。MeloSnow 继续使用现有 QuickJS 宿主、能力声明、平台 ID 校验、配置世代隔离和音质协商。[脚本宿主](https://github.com/lyswhut/lx-music-desktop/blob/84b463818107c13933505d937519f3554225f537/src/main/modules/userApi/renderer/preload.js)

## MeloSnow 行为

1. 仍按本地资源、已启用的洛雪音源、原生音源、原有补源链的顺序解析。保留杰翔的优先级、用户音源顺序、第三方授权、配置世代检查（`LxConfigurationRevision`）、仅会员补源、地区及版权判断和原有补源策略。
2. 洛雪选出的流失效或持续缓冲时，先重新解析并排除本次失败的地址。脚本可返回新地址。继续失败时，本次队列条目跳过已导致故障的脚本，再按原顺序尝试其余可用音源。一次播放条目最多自动恢复两次。
3. 同一首歌在队列中的不同条目独立。重新准备时沿用当前队列、曲目索引和播放位置。暂停、切歌或更换播放器会阻止已排队的旧恢复动作。播放恢复限制与预取、下载、分析缓存分开。
4. 加载监测为正在解析的洛雪请求预留约 45 秒窗口。超过窗口时停止这次加载。短暂缓冲仍走现有的 Media3 机制，重开时继续使用原有媒体请求头白名单和字节缓存隔离。

## 整合修复说明（相对旧分支 `feat/lx-auto-source-recovery`）

- 将补丁升级为 `patches/100-lx-recovery-resolution.patch` 与 `patches/101-lx-media3-recovery.patch`，并在 `tools/prepare.py` 中改为按补丁数字前缀自然排序，彻底避免 `100+` 号段补丁与既有 `02`–`99` 补丁错序或冲突。
- 完整保留 PR #8 的 `NeteasePlaybackResolver` 并发票据淘汰机制（`PlaybackResolutionTickets`）与 PR #12 的 `LxUserPlaybackResolver` `sourceConsent` / `scopeCurrent` 配置世代隔离检查。
- 修正 `LxPlaybackDeviceTest` 新增恢复夹具在 PR #12 授权收紧后的 `LxUserPlaybackResolver(context) { true }` 注入，并将 `tools/device-smoke.sh` 预期用例数同步更新为 15 项。

## 测试边界

- 5 项 JVM 专项用例（`LxStreamRecoveryTest`）覆盖地址刷新、两次上限、队列隔离、旧解析结果和解析等待上限。
- Android Instrumentation 用例（`LxPlaybackDeviceTest#media3RestartsAtTheSamePositionWithAnotherLxScriptAfterTwoExpiredLinks`）使用多个导入脚本、测试拦截器及合成 WAV，覆盖实际 Media3 失效地址、换源、进度和下一首路径，并在本地完成 `:app:compileDebugAndroidTestKotlin` 编译校验（真机执行需连接 Android 设备）。
