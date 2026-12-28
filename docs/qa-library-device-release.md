# MeloSnow 用户数据、收藏导入、平板适配与签名发布 QA 验收报告

- **测试分支**：`qa/library-device-release`（基于 `main` @ `b0ce0d6`）
- **测试日期**：2026-12-28
- **测试边界**：不涉及局域网同步（未合并 PR #2），未修改 Agent 1 / Agent 2 核心模块，未重新生成或提交任何签名私钥。

---

## 一、收藏导入与用户数据持久化测试报告

| 测试项 | 覆盖方式 | 结果 | 关键验证点与说明 |
| --- | --- | --- | --- |
| 1. 已支持平台授权登录（网易云 / QQ / 酷狗 / 酷我） | 源码审计 + JVM 单测（`NeteaseSessionStore`、`QQMusicSessionStoreTest`、`MeloXPhoneCodeLoginTest` 等） | 离线通过 / 真机待测 | 网易云走 `SecureSessionPreferences`（AES256-GCM 加密存储 + 旧明文迁移），QQ/酷我/酷狗使用应用私有存储；`AndroidManifest.xml` 设置 `allowBackup="false"` 防止凭证外泄。无真实账号真机交互。 |
| 2. 登录持久化、过期、退出与重新登录 | 源码审计 + JVM 单测（`SessionPreferenceMigration`、`QQMusicSessionStoreTest`） | 离线通过 / 真机待测 | `NeteaseSessionStore.clearWebViewCookies()` 与 `QQMusicSessionStore.clear()` 仅按平台域名与 Cookie 名精准清理，退出单一平台不影响其余已登录平台；`reloadFromStorage()` 避免独立登录 Activity 返回后状态陈旧或 A/B 账号串号。 |
| 3. 收藏歌曲、歌单、专辑、歌手导入 | JVM 单测（`ImportedPlaylistsTest`、`ImportedCollectionsTest`、`MeloSnowLibraryQaTest`） | 通过 | 覆盖网易云、QQ、酷狗、酷我、咪咕五平台元数据与关联插件 ID 校验（`collectionCatalogId`）；本机副本剥离私有写权限（`isEditable=false`、`playlistWriteScope=null`）。 |
| 4. 单个导入、批量导入、导入进度 | JVM 单测（`ImportedPlaylistsTest`） | 通过 | `ImportedPlaylists.checkpoint()` 仅持久化选中歌单摘要，不存账号凭证；逐单原子落盘，失败项保留选中状态支持断点续传。 |
| 5. 重复导入去重、导入失败重试 | JVM 单测（`ImportedPlaylistsTest`、`ImportedCollectionsTest`、`LibrarySnapshotTest`） | 通过 | `readImportPages()` 拦截分页循环、总数冲突、负数总数、超限页数及中途切换账号；同长度改名/调序通过逐行比对触发更新，保留歌单内有意重复曲目。 |
| 6. 跨平台歌曲身份匹配 | JVM 单测（`LxRecordingMatchTest`、`MeloSnowLibraryQaTest`） | 通过 | 统一收藏合并按标准化身份与有效 ISRC 区分录音版本（录音室版与 Live 版不误合并，同录音跨平台不重复）。 |
| 7. 统一音乐资料库访问与退出留存 | 源码审计 + JVM / DeviceTest 编译 | 离线通过 / 真机待测 | 导入副本保存在 `noBackupFilesDir/imported-playlists` 与 `imported-collections`，退出原平台后副本与统一「我喜欢」保留。 |
| 8. 收藏修改、删除与重启/崩溃恢复持久化 | 发现并修复缺陷 #1 + JVM 单测（`ImportedSnapshotWriteTest`） | **修复后通过** | **缺陷 #1**：此前 `ImportedPlaylists.list()` / `existingIds()` / `transferSnapshots()` 与 `ImportedCollections.list()` / `transferSnapshots()` 仅扫描基础文件名，若写入中途进程被杀遗留 `AtomicFile` `.bak` 备份文件，重启后副本会从列表和导出中消失。已通过 `snapshotEntries()` 统一纳入 `.bak` 恢复（忽略未提交的 `.new`），并通过单测回归。 |
| 9. 本地数据备份、导出、恢复 | JVM 单测（`LibraryTransferTest`、`LibrarySnapshotTest`、`MeloSnowLibraryQaTest`）+ `LibraryTransferDeviceTest` 编译 | 通过 | `LibraryTransfer` 覆盖 favorites + imported playlists + imported collections，完整剥离 Cookie/Token/私有链接/账号标识；导出前先校验编码，避免损坏数据覆盖已有导出文件；恢复兼容历史 `melosnow-favorites` v1 格式且幂等。 |
| 10. 数据库/存储迁移与旧版本兼容 | 源码审计 + JVM 单测（`MeloXTrackJson`、`SessionPreferenceMigration`、`LibrarySnapshotTest`） | 通过 | `MeloXTrackJson` 通过 `persistenceExtras` 保留未知字段与枚举以防升级降级丢失数据；`SessionPreferenceMigration` 仅在加密落盘成功后清理旧明文偏好。 |

### 用户自定义 LX 音源（杰翔聚合音源 v2.4.9）兼容性验证

- **脚本获取说明**：用户提供的 Gitee 原始路径返回 HTTP 404（Gitee raw 接口限制），经由 Gitee 公开 v5 API（blob `641fd048ef15e3b685ea679d6798b993c2b0ec55`）仅下载到临时目录离线核验，**未向仓库提交任何第三方音源脚本**。
- **兼容性结果**：
  - 头部注解（`@name 杰翔聚合音源`、`@version 2.4.9`、多行 `@changelog`、`@tx_cookie`/`@wy_cookie`）可被 `LxUserSourceStore.looksLikeLxMusicSource()` 与 `LxUserScriptMetadata.parse()` 正确识别解析。
  - 在与 `LxUserRuntime.kt` 一致的 `globalThis.lx` 沙箱契约（`EVENT_NAMES`、`currentScriptInfo.rawScript`、`version="2.0.0"`、`env="mobile"`、`utils.crypto.md5`/`aesEncrypt`、`utils.buffer.bufToString`、`setTimeout`）下执行初始化成功，声明支持 `tx`/`wy`/`kw`/`kg`/`mg` 五平台 `musicUrl` 动作。
  - `buildLxMusicInfo()` 对五平台输出的扁平字段（`songmid`、`strMediaMid`、`id`、`hash`、`_types[quality].hash`、`copyrightId`、`name`、`singer`）与脚本读取字段完全对齐，合成请求 5/5 平台正常返回。
  - 注：真机 QuickJS JNI 执行与真实在线音源播放需在连接物理设备后由用户使用授权网络环境复测。

---

## 二、手机与平板设备兼容性矩阵（Xiaomi 13 / Redmi Pad Pro）

严格复用既有 MeloX Compose 组件与主题体系，未改动视觉风格与 Agent B 平板 UI 代码。

| 设备与场景 | 窗口代表尺寸（dp） | 预期布局行为 | 自动化验证 | 真机验收状态 |
| --- | --- | --- | --- | --- |
| Xiaomi 13 竖屏 | `393 × 873` | 单栏浏览、单栏播放页、底部 Mini Player | `MeloSnowDeviceCompatibilityMatrixTest` 通过 | 待真机截图/手势验收 |
| Xiaomi 13 横屏 | `873 × 393` | 高度 `< 420dp`，保持单栏列表与单栏播放页，避免挤压 | `MeloSnowDeviceCompatibilityMatrixTest`、`MeloXSplitChromeLayoutTest` 通过 | 待真机挖孔/系统栏验收 |
| Redmi Pad Pro 横屏 | `1280 × 800` / `1024 × 640` | 双栏主壳（左栏浏览 + 右栏详情，每栏 `>= 360dp` 可拖动）+ 双栏横屏播放页（左封面控制 + 右歌词/队列） | `MeloSnowDeviceCompatibilityMatrixTest`、`MeloSnowTabletPanesTest`、`MeloXTabletLandscapeLayoutTest` 通过 | 待真机拖动与帧率验收 |
| Redmi Pad Pro 竖屏 | `800 × 1280` / `640 × 1024` | 主壳退回单栏，播放页退回单栏，返回栈保留 `Hub -> Artist -> Album` 层级 | `MeloSnowDeviceCompatibilityMatrixTest`、`MeloSnowLibraryPaneNavigationTest` 通过 | 待真机旋转连续性验收 |
| 分屏 / 自由窗口边界 | `630 × 800`、`500 × 640`、`839 × 600`、`840 × 420`、`840 × 419` | `>= 840×420dp` 开启列表详情双栏，`>= 840×480dp` 开启播放双栏，低于阈值自动回退单栏 | `MeloSnowDeviceCompatibilityMatrixTest`、`MeloSnowTabletWindowPolicyTest` 通过 | 待真机多窗口拖拽验收 |
| 短高度横屏与内容溢出/裁剪 | `850 × 450`、`894 × 600`、`1280 × 800` | 封面随可用高度先收缩，保证顶部留白 `>= 12dp` 且控制区不超出底部边界 | `MeloXTabletLandscapeLayoutTest`、`MeloSnowDeviceCompatibilityMatrixTest` 通过 | 待真机小窗/键盘验收 |
| 深色模式与系统字体缩放 | `fontScale > 1.15f`、`uiMode` 切换 | 歌单/专辑右栏窄窗或大字号自动降为单列曲目（`patches/78`）；`MainActivity` 处理 `uiMode` 变更不中断播放，子页重建窗口底色 | 源码核验（`AndroidManifest.xml`、`patches/78`） | 待真机 1.3x–1.5x 字号验收 |
| 切后台与进程重建 | `onSaveInstanceState` / `rememberSaveableStateHolder` | `MainActivity` 持久化 `melox_detail_pages` 并通过 `SaveableStateProvider` 保留状态，媒体服务独立常驻 | 源码核验（`MainActivity.kt`） | 待真机后台杀进程恢复验收 |

---

## 三、APK 固定签名与覆盖安装验证结果

- **持久化签名配置核查**：
  - GitHub Actions Secrets `MELOSNOW_SIGNING_KEYSTORE_B64`、`MELOSNOW_SIGNING_PASSWORD` 与 Variable `MELOSNOW_SIGNER_SHA256` 已正确配置，仓库无私钥提交。
  - 固定签名证书 SHA-256：`349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16`（`CN=MeloSnow, O=Personal Development`，RSA 3072，APK Signature Scheme v2 + v3，v4 关闭）。
- **跨构建实包校验矩阵**（使用新增的 `tools/verify-upgrade-compat.sh` 对已下载的真实 CI APK 执行）：

| 对比组合 | 包类型 | 旧版 `versionCode` / 签名 | 新版 `versionCode` / 签名 | 判定结果 |
| --- | --- | --- | --- | --- |
| `main` #121 → #122 | `arm64-v8a` | `153` / `349dc380...931c16` (`persistent`) | `154` / `349dc380...931c16` (`persistent`) | `OK_UPGRADE`（可原位覆盖升级） |
| `main` #122 → #123 | `arm64-v8a` | `154` / `349dc380...931c16` (`persistent`) | `155` / `349dc380...931c16` (`persistent`) | `OK_UPGRADE`（可原位覆盖升级） |
| `main` #122 → #123 | `universal` | `154` / `349dc380...931c16` (`persistent`) | `155` / `349dc380...931c16` (`persistent`) | `OK_UPGRADE`（可原位覆盖升级） |
| `main` #123 → #122（降级） | `arm64-v8a` | `155` / `349dc380...931c16` (`persistent`) | `154` / `349dc380...931c16` (`persistent`) | `FAIL_VERSION_DOWNGRADE`（准确识别版本号回退，退出码 12） |
| 历史旧预览 #99 → `main` #123 | `arm64-v8a` | `33` / `ea976adb...fe4c70e` (`preview`) | `155` / `349dc380...931c16` (`persistent`) | `FAIL_SIGNATURE_MISMATCH`（准确识别旧临时调试签不可直接覆盖，不卸载用户应用，退出码 11） |
| `main` #123 → PR 分支预览 #143 | `arm64-v8a` | `155` / `349dc380...931c16` (`persistent`) | `175` / `0043cc04...0881d28f` (`preview`) | `FAIL_SIGNATURE_MISMATCH`（准确区分正式固定签与非 main 分支预览签，退出码 11） |

- **真机覆盖安装与升级后数据/设置/音源配置留存状态**：
  - 当前云端容器无连接 ADB 设备且无 `/dev/kvm`，**未在实机上执行 `adb install -r` 及 `tools/device-smoke.sh`**。
  - 待连接 Xiaomi 13 / Redmi Pad Pro 后，按以下步骤完成实机终验：
    1. 隔离包冒烟测试（不触碰用户正常包数据）：`bash tools/device-smoke.sh <SERIAL>`
    2. 升级前只读兼容性预检：`MELOSNOW_SIGNER_SHA256=349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16 bash tools/verify-upgrade-compat.sh <run122-apk> <run123-apk>`
    3. 实机覆盖安装：`adb -s <SERIAL> install -r <run122>/app-arm64-v8a-debug.apk` → 导入测试收藏、歌单与杰翔音源并调整设置 → `adb -s <SERIAL> install -r <run123>/app-arm64-v8a-debug.apk` → 确认无须卸载、所有数据与音源配置保留。

---

## 四、自动化测试执行汇总

- `bash tools/test-signing.sh`：**通过**（12 项全过，含真实 Build-Tools 37.0.0 `apksigner` 与 `verify-upgrade-compat.sh` 回归）
- 本地全量 JVM 单测（`:app:testDebugUnitTest`）：**369 份 JUnit XML，共 1725 项 — 1720 通过、5 跳过、0 失败、0 错误**（较基线 +7 项新增用例全部通过）
- 本地 Android Instrumentation 编译（`:app:compileDebugAndroidTestKotlin`）：**通过**
- `tools/device-smoke.sh`：**未执行**（无已连接 ADB 设备，已通过编译检查）
