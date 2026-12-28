# MeloSnow 多平台收藏、统一资料库、平板适配与 APK 升级兼容性报告

- **分支**：`feat/library-tablet-polish`（基于 `main` @ `521aba1`）
- **目标设备**：Xiaomi 13（手机竖屏基准）、Redmi Pad Pro（12.1 英寸平板横屏/竖屏/分屏）
- **视觉原则**：全面复用 MeloX / MeloSnow 现有页面结构、Glasmio 玻璃材质、字体、配色与交互逻辑，不做视觉重构
- **边界遵守**：未开发局域网自动同步或云端账号同步；未修改其他 Agent 负责的统一搜索核心（`LxUnifiedSearch*`）与播放解析核心（`LxPlaybackPriority*` / `LxUserPlaybackResolver` / `ProviderPlaybackResolver`）；未重新生成或提交任何签名私钥；未提交用户提供的第三方 JS 音源文件或任何真实 Cookie/凭证

---

## 一、提交记录（按独立功能分步提交）

| 阶段 | 提交号 | 范围说明 |
| --- | --- | --- |
| 阶段 1 | `d70b3d3` | 统一多平台收藏、跨平台歌曲身份匹配与去重、单歌单导入与失败重试、资料库搜索/筛选/排序、本地歌单安全编辑（保留远端信息） |
| 阶段 2 | `d616745` | Redmi Pad Pro 平板资料库多列自适应网格（专辑/歌手 2–4 列、歌曲 2 列）、840dp 分栏边界四舍五入统一、全平台专辑/歌手标签页可见性 |
| 阶段 3 | 本次提交 | 完整测试报告、Xiaomi 13 / Redmi Pad Pro 布局适配报告与 APK 升级安全验证矩阵 |

---

## 二、多平台收藏体系与统一资料库测试报告

### 2.1 核心改动摘要

1. **统一资料库组织器**（`overlay/android/app/src/main/kotlin/com/lladlam/melox/core/music/provider/MeloSnowLibraryOrganizer.kt`）
   - **跨平台歌曲身份匹配与去重**（`deduplicateTracks`）：保留完整 `MusicTrack` 原始平台/ID 元数据，通过规范化标题 + 歌手 + 时长容差（≤10s）去重，同时显式保护 ISRC 冲突及不同版本（Live / Remix / DJ / 伴奏 / Demo），合并重复项时择优保留高音质或封面更完整的版本。
   - **统一搜索、筛选与排序**（`organizeTracks` / `organizePlaylists` / `organizeAlbums` / `organizeArtists`）：支持按名称 A-Z / Z-A、曲目数降序、平台分组排序与关键词检索。
   - **导入状态与重试辅助**（`summarizeBatch` / `importRowSubtitle`）：清晰展示「已导入本机 / 上次未完成 / 上次导入失败 · 可重试」状态并支持仅重试失败项。
2. **本地歌单安全编辑**（`overlay/android/app/src/main/kotlin/com/lladlam/melox/core/music/provider/ImportedPlaylists.kt`）
   - 新增原子写编辑方法 `renameLocal`、`removeTrackLocal`、`reorderTrackLocal`、`addTracksLocal`，所有操作走 `.new -> .bak -> atomic replace` 写盘与 revision 校验，并在头部保留原平台 `source` 与 `id`，**绝不修改或删除远端平台歌单**。
3. **跨平台导入体验与统一入口**（`patches/88-library-import-and-unified-access.patch`、`patches/89-tablet-library-grid-and-pane-polish.patch`）
   - `PlaylistMigrationScreen.kt`：新增一键「导入收藏歌曲到『我喜欢』」、单歌单快捷「导入 / 更新」按钮、行级状态提示与「重试失败项 (N)」入口。
   - `LibraryScreen.kt` & `SonifyLibraryHost.kt`：解除此前 `source == MusicSource.Local` 才能看到 `ImportedPlaylists` / `ImportedCollections` 的限制；即使默认处于网易云页面或未登录状态，也可通过统一资料库访问已导入的歌单、专辑与歌手；在资料库顶部增加轻量排序与「仅本机导入」筛选标签；支持在本地导入歌单内左滑移除歌曲与移除本地副本（带确认弹窗，明确不触碰远端）。

### 2.2 需求逐项验收矩阵

| # | 验收项 | 自动化验证结果 | 验证依据 | 真机待验收项 |
| --- | --- | --- | --- | --- |
| 1 | 各已支持平台授权登录机制 | 已通过（逻辑与状态层） | `ProviderAccountDirectory`、`MeloSnowLibraryPolishTest` | 真机各平台扫码/WebView 授权实测 |
| 2 | 登录状态持久化、过期、退出、重新登录 | 已通过（JVM 单元测试） | `providerAccountLifecycleSupportsLoginPersistenceExpiryLogoutAndRelogin` | 真机切后台/重启及会话过期刷新实测 |
| 3 | 歌曲、歌单、专辑、歌手收藏导入 | 已通过（逻辑/写盘/UI 编译） | `ImportedPlaylistsTest` (12)、`ImportedCollectionsTest` (5)、`PlaylistMigrationScreen` | 真机带测试账号完整导入流程 |
| 4 | 单个导入、批量导入、进度与失败重试 | 已通过（JVM 单元测试） | `batchProgressRetrySummaryAndRowSubtitlesRemainAccurate`、`PlaylistMigrationScreen` | 真机弱网断流触发失败重试实测 |
| 5 | 跨平台歌曲身份匹配与重复收藏去重 | 已通过（JVM 单元测试） | `crossPlatformTrackMatchingDeduplicatesAndPreservesDistinctVersions`、`MeloSnowLibraryQaTest` | 真机多平台同名歌曲混合导入验证 |
| 6 | 导入收藏通过统一音乐资料库访问 | 已通过（逻辑/UI 编译） | `LibraryScreen` & `SonifyLibraryHost` 全平台展示 `importedRows` / `importedAlbums` / `importedArtists` | 真机在网易云/本地/Sonify 外观下切换验证 |
| 7 | 资料库搜索、筛选、排序与分类 | 已通过（JVM 单元测试） | `libraryOrganizerFiltersSortsAndGroupsAcrossSources` | 真机搜索框与排序胶囊交互手感验收 |
| 8 | 歌单编辑与本地收藏持久化 | 已通过（逻辑/原子写测试） | `ImportedPlaylists` 原子编辑、`ImportedSnapshotWriteTest` (2) | 真机删除本地歌单曲目并杀进程重启复查 |
| 9 | 备份、导出、恢复与数据库/旧格式迁移 | 已通过（JVM 单元测试） | `LibraryTransferTest` (5)、`backupExportRestorePreservesPlaylistsCollectionsAndLegacyFavoritesFormat`（含 `melosnow-favorites` v1 兼容） | 真机导出备份文件并重新导入验证 |
| 10 | 导入中断、应用崩溃、重启数据一致性 | 已通过（JVM 单元测试） | `snapshotEntriesRecoverAtomicBakBackupsAndIgnoreUncommittedNewFiles`、`resumeOnlyOffersRowsStillVisibleToTheOriginalAccount` | 真机导入中途强杀后恢复续传实测 |
| 11 | 保留原平台收藏信息，不擅自修改远端 | 已通过（静态与单元测试） | `ImportedPlaylists.header` 仅写本地副本，不保存写权限 grant，不触发远端写 API | 真机移除本地副本后确认远端平台无变更 |

---

## 三、Xiaomi 13 与 Redmi Pad Pro 布局适配报告

### 3.1 核心改动摘要

1. **平板多列布局与边界策略**（`overlay/android/app/src/main/kotlin/com/lladlam/melox/ui/layout/MeloSnowTabletGridPolicy.kt`）
   - 统一使用 `widthDp.roundToInt()` / `heightDp.roundToInt()` 计算横屏分栏门槛（`MeloXListDetailLayout.kt`、`MeloXApp.kt` 与 `MeloXAdaptiveLayout.kt` 完全同源，消除 `839.7dp` 截断成 `839` 导致的 1px 抖动）。
   - 基于当前内容面板真实宽度（`LocalMeloXPaneSize ?: LocalWindowInfo`，已扣除侧边导航栏 80dp 与分栏分隔线）及系统字体缩放（`fontScale`）动态计算资料库列数。
2. **音乐资料库多列渲染**（`patches/89-tablet-library-grid-and-pane-polish.patch`）
   - `MeloXLibraryCoverListPage`（专辑 / 歌手）：`columns == 1` 时保持原 1 列行布局（Xiaomi 13 像素零变化）；`columns > 1` 时切换为方形封面多列卡片网格，末行不足时以 `Spacer(weight(1f))` 对齐避免拉伸。
   - `MeloXLibrarySongsPage`（喜欢歌曲 / 听歌历史）：`columns == 1` 时保持原 1 列布局；Redmi Pad Pro 竖屏（800dp）及非分栏横屏（1280dp）自动升级为双列曲目布局，并在大字体（`fontScale > 1.25f`）时自动降回单列防止文字截断。

### 3.2 设备断点与多形态兼容矩阵

| 设备 / 形态 | 窗口尺寸 (dp) | 设备档位 | 横屏分栏 (List-Detail) | 侧边导航 / 底栏 | 专辑/歌手列数 | 歌曲列表列数 | 歌单详情列数 | 播放页双栏 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **Xiaomi 13 竖屏** | `393 × 873` | `Phone` | 否（单栏） | 原生底栏 | **1 列（原样式）** | **1 列（原样式）** | 1 列 | 否（竖屏原样） |
| **Xiaomi 13 横屏** | `873 × 393` | `Phone` | 否（单栏） | 紧凑横栏 | ≤2 列 | **1 列** | 1 列 | 否（防误入平板/车机） |
| **Redmi Pad Pro 横屏（默认缩放）** | `1280 × 800` | `Tablet` | **是**（左/右 ≥360dp） | 支持侧栏 80dp + 顶/底自由槽位 | **2 列**（左栏 560dp） | **1 列**（左栏陪右详情） | 2 列（右栏可读字体下） | **是**（左控右词/队列） |
| **Redmi Pad Pro 横屏（高缩放）** | `1024 × 640` | `Tablet` | **是**（左/右 ≥360dp） | 支持侧栏 80dp | 1–2 列 | 1 列 | 1–2 列 | **是** |
| **Redmi Pad Pro 横屏（关闭分屏）** | `1280 × 800` | `Tablet` | 否（全宽） | 顶部/底部胶囊 | **4 列** | **2 列** | 2 列 | 否（按用户设置关闭） |
| **Redmi Pad Pro 竖屏** | `800 × 1280` | `Tablet` | 否（单栏） | 原生底栏 | **3 列** | **2 列** | 2 列 | 否（竖屏沉浸播放页） |
| **Redmi Pad Pro 50/50 分屏** | `630 × 800` | `Tablet` | 否（单栏防挤压） | 紧凑底栏 | **2 列** | 1 列 | 1–2 列 | 否 |
| **Redmi Pad Pro 窄分屏** | `500 × 640` | `Tablet` | 否（单栏） | 紧凑底栏 | **1 列** | 1 列 | 1 列 | 否 |
| **Redmi Pad Pro 竖屏 + 1.5x 大字体** | `800 × 1280` (`1.5f`) | `Tablet` | 否 | 原生底栏 | **自动降为 2 列** | **自动降为 1 列** | 1 列 | 否 |

### 3.3 页面与交互专项检查

- **首页 / 发现页**（`MeloXDiscoveryScreens.kt`）：已接入 `window.gridColumns`（Compact 2 列 / Medium 3 列 / Expanded 4 列）与宽屏推荐卡片宽度（390dp vs 320dp）。
- **搜索结果页**（`SearchScreen.kt`）：已接入 `window.gutter` 左右留白与分类网格 `window.gridColumns.coerceIn(2, 4)`；本次未修改统一搜索核心逻辑。
- **歌单 / 专辑 / 歌手详情**（`LibraryScreen.kt`、`MeloXListDetailLayout.kt`）：支持左列表右详情双栏联动、详情页内二级跳转压栈（`MeloXDetailPaneState.open` / `pop`）及返回栈保留；`selectedPlaylist` / `selectedAlbum` / `selectedArtist` 使用 `rememberRetainedPageState`，`librarySort` / `libraryLocalImportsOnly` / `selectedPage` 使用 `rememberSaveable`，旋转或切换分屏尺寸不丢状态。
- **横屏播放页与队列**（`MeloXIOSNowPlayingScene.kt`）：已通过 `MeloSnowDeviceCompatibilityMatrixTest` 验证 `1280×800dp` 与 `1024×640dp` 下封面与控制条始终在窗口安全范围内（无顶/底裁剪），分栏分隔比例 `0.25f..0.7f` 均满足左右最小宽度约束。

---

## 四、APK 固定签名与升级兼容性验证

### 4.1 固定签名体系检查

- 未重新生成任何私钥，未改动 GitHub Secrets 或签名工作流；`bash tools/test-signing.sh` 全项通过（`Signing configuration regression passed.`）。
- **正式主线固定签名 vs 分支预览签名严格区分**：

| 产物来源 | `applicationId` | `versionCode` | `versionName` | 签名证书 SHA-256 | 签名类型 | v2 / v3 | 是否可直接覆盖主线旧版 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| **主线正式包（`main` CI Run #163）** | `io.github.stdinin.melosnow.dev` | `195` | `0.8.1` | `349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16` | `persistent`（固定持久化签名） | `true / true` | **是**（已验证与 Run #156 `versionCode=188` 同证书 `OK_UPGRADE`） |
| **本分支预览包（`feat/library-tablet-polish` 本地构建）** | `io.github.stdinin.melosnow.dev` | `33` | `0.8.1` | `f252f8b478dd88e6becdab5fe64880e9626a2667fb9dac59b70bde569ea48997` | `preview_or_other`（分支临时调试签名） | `true / false` | **否**（见下方安全拦截结果） |

### 4.2 覆盖安装兼容性脚本验证结果

- **已验证产物**：
  - `app-arm64-v8a-debug.apk`（69 MB）与 `app-universal-debug.apk`（86 MB）均通过 ZIP 完整性校验、`aapt dump badging` 与 `apksigner verify`。
- **主线固定签名包 vs 分支预览包对比**（`tools/verify-upgrade-compat.sh`）：
  ```text
  old=app-arm64-v8a-debug.apk applicationId=io.github.stdinin.melosnow.dev versionCode=195 versionName=0.8.1 signer=349dc380... (persistent)
  new=app-arm64-v8a-debug.apk applicationId=io.github.stdinin.melosnow.dev versionCode=33 versionName=0.8.1 signer=f252f8b4... (preview_or_other)
  verdict=FAIL_SIGNATURE_MISMATCH (INSTALL_FAILED_UPDATE_INCOMPATIBLE; do NOT auto-uninstall without user backup)
  EXIT_CODE=11
  ```
- **升级安全结论**：
  1. 分支预览 APK 与主线固定签名 APK 的签名区分机制工作正常，工具能准确识别 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` 并禁止擅自卸载用户已有应用。
  2. 本 PR 合并到 `main` 后，由 `main` 分支 Android CI 自动使用仓库持久化签名（`349dc380...`）及递增 `versionCode`（> `195`）打包，用户在 Xiaomi 13 / Redmi Pad Pro 上可直接覆盖安装，收藏、设置、本地歌单副本与用户已导入的 JS 音源配置（如 `杰翔聚合音源 v2.4.9`）全部保留。

---

## 五、自动化测试与构建汇总

| 验证项目 | 命令 / 来源 | 结果 |
| --- | --- | --- |
| 固定签名回归 | `bash tools/test-signing.sh` | **通过** |
| 全量 JVM 单元测试 | `:app:testDebugUnitTest` | **通过**（381 个测试集，1776 项测试：1771 通过，0 失败，0 错误，5 上游既有跳过） |
| 新增资料库与收藏测试 | `MeloSnowLibraryPolishTest` | **5/5 通过** |
| 新增平板网格与边界测试 | `MeloSnowTabletGridPolicyTest` | **4/4 通过** |
| 既有资料库 / 兼容矩阵测试 | `MeloSnowLibraryQaTest`(3)、`ImportedPlaylistsTest`(12)、`ImportedCollectionsTest`(5)、`LibraryTransferTest`(5)、`MeloSnowDeviceCompatibilityMatrixTest`(3)、`MeloSnowTabletPanesTest`(2) | **全部通过** |
| Android Instrumentation 编译 | `:app:compileDebugAndroidTestKotlin` | **通过** |
| Debug APK 构建（含 ABI 拆分） | `:app:assembleDebug` | **通过**（生成 `arm64-v8a`、`armeabi-v7a`、`universal`） |
| 第三方测试音源兼容检查 | 本地只读检查 `杰翔聚合音源 v2.4.9`（未入库） | 仅声明 `actions: ['musicUrl']`；相关 `LxUserSource*` / `LxPlaybackPriority*` 全量单测无回归 |

---

## 六、真机待验收项（当前无物理 ADB 设备连接）

> 说明：当前构建环境为无头 Linux 容器（`adb devices` 为空），**严格区分自动化测试与真机验收，不将编译和单测通过视为真机验收通过**。合并至 `main` 生成固定签名 APK 后，请在目标设备按以下清单复验：

### Xiaomi 13（手机竖屏基准）
- [ ] 使用 `main` 固定签名新包覆盖安装现有 Run #163（`versionCode=195`），确认不报签名冲突，原有「我喜欢」、歌单、设置及 `杰翔聚合音源 v2.4.9` 配置均无丢失。
- [ ] 资料库（歌曲 / 歌单 / 专辑 / 歌手）竖屏仍为单列原视觉风格，顶部排序/筛选胶囊与搜索框不遮挡状态栏或底栏。
- [ ] 导入单歌单、批量歌单与收藏歌曲，并在弱网下验证单条失败重试及本地歌单内左滑移除曲目。
- [ ] 导入用户提供的 `杰翔聚合音源 v2.4.9` 后，验证从统一资料库点击收藏歌曲可正常起播。

### Redmi Pad Pro（12.1 英寸平板）
- [ ] 横屏（`1280×800dp`）下侧边导航栏与左列表/右详情双栏联动正常，拖动分隔线流畅无 1px 闪烁或内容裁切。
- [ ] 竖屏（`800×1280dp`）下专辑/歌手显示 3 列方形封面网格、歌曲显示 2 列布局；切回横屏分栏后左栏自动收敛为 2 列封面 + 1 列歌单/歌曲。
- [ ] HyperOS 50/50 分屏与自由小窗拖动缩放时，选中歌单/专辑/歌手详情、返回栈及当前播放进度不丢失。
- [ ] 横屏全屏播放页及播放队列布局、深色模式切换、系统大字体（1.3x–1.5x）均无文字重叠或控件裁切。
