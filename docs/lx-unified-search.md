# MeloSnow：LX Music 风格统一搜索架构与测试报告

> 分支：`feat/lx-unified-search`（基于 `main` 基线 `7717b8e`）  
> 目标：参考上游 `lyswhut/lx-music-mobile` 与 `lyswhut/lx-music-desktop` 的搜索架构，将 MeloSnow 升级为解耦、并发、可分页、容错隔离的统一搜索与四级优先播放系统。

---

## 1. 上游 LX Music 源码研究结论

对照 `lyswhut/lx-music-mobile`（`src/core/search/music.ts`、`src/core/search/songlist.ts`、`src/store/search/music/action.ts`）与 `lyswhut/lx-music-desktop`（`src/renderer/store/search/music/action.ts`、`src/renderer/store/search/songlist/action.ts`），提炼出 6 项核心工程实践并复用到 MeloSnow：

| 维度 | LX Music 上游实现 | MeloSnow 改造落地 |
| --- | --- | --- |
| 多源并发调度 | `sourceId == 'all'` 时通过 `Promise.all` 并发调度各在线平台 | `LxUnifiedSearchEngine.dispatchPaged` 使用 `coroutineScope { async { withTimeout(...) } }.awaitAll()` 并发调度歌曲、歌手、专辑、歌单四类搜索 |
| 请求取消与防乱序 | `listInfo.key = "${page}__${text}"` 丢弃过期回调 | `LxUnifiedSearchSession` 结合协程 `Job.cancel()` 与单调 `AtomicLong` token，旧请求即时取消并丢弃过期结果；底层 `LxSongSearch` / `LxTipSearch` 绑定 OkHttp `call.cancel()` |
| 分页边界跳过 | 记录单源 `maxPages[source]`，翻页超出该源最大页时跳过 | `LxUnifiedPagination.exhaustedAt` 按 `(type, query, sources, pageSize, generation)` 追踪已耗尽来源；失败/超时来源不标记耗尽，保持可重试 |
| 排序与去重 | `similar(keyword, "${item.name} ${item.singer}")` + `deduplicationList` | `lxSearchOrder` + `lxDeduplicateAndRankSongs`，支持同源去重与跨源同录音折叠，同时按 `LxSongVersion` 严格保留同名不同版本（Original / Live / DJ / Remix / Instrumental） |
| 搜索建议与历史 | 独立 `tipSearch` 接口 + 上限去重前置历史 | `LxUnifiedSearchEngine.suggest` 支持多平台顺序回退与超时隔离；`LxSearchHistoryController` 与 `SearchHistoryStore` 实现大小写无关去重、置顶与上限裁剪 |
| 搜索与播放解耦 | 公共搜索直接走平台公开目录接口，自定义 JS 音源仅声明 `musicUrl` 等动作 | `LxJsSourceCapability` 与 `LxUnifiedSearchEngine.planSources` 将公共目录搜索与 JS 播放源彻底解耦 |

---

## 2. 杰翔音乐源（JS）接口能力审计

针对用户提供的 `杰翔聚合音源 v2.4.9`（源脚本不提交至仓库，仅在隔离环境中离线静态分析其 `EVENT_NAMES.inited` 声明与 `request` 分发分支）：

| 接口 | 支持状态 | 依据与结论 |
| --- | --- | --- |
| `search` | **不支持** | `inited` 未声明 `search`，`request` 分发器落入 `default: Promise.reject('action not support: ' + action)` |
| `musicUrl` | **支持** | `inited` 显式声明 `tx`、`wy`、`kw`、`kg`、`mg` 的 `actions: ['musicUrl']` |
| `lyric` | **不支持** | 未声明，调用将被脚本拒绝 |
| `pic` | **不支持** | 未声明，调用将被脚本拒绝 |
| `album` | **不支持** | 未声明，调用将被脚本拒绝 |
| `artist` | **不支持** | 未声明，调用将被脚本拒绝 |

**架构决策**：
- **不将杰翔接入公共搜索调度器**（`LxJsSourceCapability.canParticipateInSearch == false`），避免将公共搜索与 JS 音源绑定。
- **将杰翔纳入播放解析最高优先级（Tier 1）**，在仅启用公共搜索或杰翔搜索不可用时，搜索仍可独立通过 LX 兼容公开目录接口完成。

---

## 3. 统一搜索与四级播放解耦架构

```mermaid
flowchart TD
    UI["SearchScreen (输入即搜索 / 建议 / 历史 / 分类 / 分页)"]
    Engine["LxUnifiedSearchEngine (歌曲 / 歌手 / 专辑 / 歌单)"]
    Tip["LxTipSearch 多平台建议回退 (kw -> wy -> tx -> kg)"]
    Catalog["LX 兼容公开目录源 (wy / tx / kg / kw / mg)"]
    Guard["ID 映射校验 validateLxTrackIdMapping"]
    T1["Tier 1: 杰翔音乐源 (musicUrl)"]
    T2["Tier 2: 其他已启用 LX JS 音源"]
    T3["Tier 3: 洛雪兼容原生音乐平台"]
    T4["Tier 4: 原有回退机制 (ThirdPartyArbiter / FallbackChain)"]

    UI --> Engine
    UI --> Tip
    Engine --> Catalog
    UI -. 点击播放 (保留原始 sourceId + originalId + rawMetadata) .-> Guard
    Guard --> T1
    T1 -->|失败 / 未启用| T2
    T2 -->|失败 / 未启用| T3
    T3 -->|失败 / 无版权| T4
```

### 3.1 核心源码清单

| 模块 | 文件 | 职责 |
| --- | --- | --- |
| 统一搜索模型与去重 | `overlay/android/app/src/main/kotlin/com/lladlam/melox/core/music/provider/LxUnifiedSearchModels.kt` | 定义 `LxUnifiedSearchType`、`LxJsSourceCapability`、`LxUnifiedSongItem`/`ArtistItem`/`AlbumItem`/`PlaylistItem`（保留原始平台、原始 ID、曲名、歌手、专辑、封面、时长、原始元数据）及版本感知去重 `lxDeduplicateAndRankSongs` |
| 统一搜索调度器 | `overlay/android/app/src/main/kotlin/com/lladlam/melox/core/music/provider/LxUnifiedSearchEngine.kt` | 四分类并发搜索、单源超时隔离（`withTimeout`）、错误隔离、LX 分页边界（`LxUnifiedPagination`）、多平台建议回退、`LxUnifiedSearchSession` 取消控制、`LxSearchHistoryController` |
| 播放优先级与 ID 守卫 | `overlay/android/app/src/main/kotlin/com/lladlam/melox/playback/LxPlaybackPriority.kt` | `orderLxScriptsForPlayback`（杰翔优先）、`validateLxTrackIdMapping`（禁止跨平台 ID 复用及元数据不匹配）、`LxPlaybackPriorityChain` 四级回退编排 |
| 播放管线接线补丁 | `patches/85-lx-playback-priority-and-id-guard.patch` | 接入 `LxUserPlaybackResolver`、`ProviderPlaybackResolver` 与 `NeteasePlaybackResolver`，落地四级播放优先级与 ID 校验 |
| 搜索 UI 辅助与接线 | `overlay/android/app/src/main/kotlin/com/lladlam/melox/ui/search/LxSearchUiSupport.kt` + `patches/86-lx-unified-search-ui.patch` | 复用现有 MeloSnow UI：输入即搜索实时预览（350ms 防抖自动取消旧请求）、多平台建议回退、四分类并发搜索与分页、分类切换页码重置、部分失败与全失败提示 |
| 网易云多源目录搜索补齐 | `overlay/android/app/src/main/kotlin/com/lladlam/melox/core/provider/netease/NeteaseCatalogSearchAdapter.kt` + `patches/87-netease-unified-catalog-search.patch` | 为 `NeteaseProvider` 补齐 `CatalogSearchCapability`（歌单/专辑/歌手分页搜索）与 `PlaylistCapability`（歌单详情），消除多源分类搜索时网易云报错缺口，并补齐实时结果点击收起键盘与清除重置逻辑 |

### 3.2 边界保护说明

本改造严格遵守模块边界，未修改：
- APK 签名与发布脚本（`tools/setup-signing.sh`、`tools/publish-debug-apks.sh`、`.github/workflows/android.yml`）
- 平板分栏布局模块（`patches/73-82`、`MeloSnowTablet*`）
- 收藏导入与资料库迁移模块（`ImportedPlaylists`、`LibraryTransfer`、`MeloXUnifiedFavorites`）

---

## 4. 测试报告

### 4.1 自动化测试总览（本地全量验证）

- **补丁准备**：`bash build.sh prepare`（87 项补丁无冲突干净应用） → **PASS**
- **签名配置回归**：`bash tools/test-signing.sh` → **PASS**
- **Android Instrumentation 编译**：`:app:compileDebugAndroidTestKotlin` → **PASS**
- **Android Debug APK 全量打包**：`:app:assembleDebug`（产出 `app-arm64-v8a-debug.apk` / `app-armeabi-v7a-debug.apk` / `app-universal-debug.apk` 并通过 `apksigner verify`） → **PASS**
- **JVM 全量单元测试**：`:app:testDebugUnitTest` → **379 个测试套件，共 1767 项测试：1762 通过，5 跳过（既有），0 失败，0 错误**（较基线 `7717b8e` 新增 **20** 项测试全部通过）。

### 4.2 需求场景覆盖矩阵

| 测试场景 | 对应测试用例 | 结果 |
| --- | --- | --- |
| 中文、英文关键词 | `LxUnifiedSearchEngineTest.chineseAndEnglishKeywordsPreserveUnifiedMetadataAndOriginalIds` | PASS |
| 空关键词 / 空白关键词 | `LxUnifiedSearchEngineTest.emptyAndBlankKeywordsReturnEmptyWithoutCallingProviders` | PASS |
| 搜索快速切换 | `LxUnifiedSearchEngineTest.rapidQuerySwitchingCancelsOlderRequestAndDiscardsStaleResults` | PASS |
| 请求取消（协程取消传播） | `LxUnifiedSearchEngineTest.explicitRequestCancellationPropagatesOutOfEngine` + `LxPlaybackPriorityTest.cancellationStopsPlaybackChainImmediately` | PASS |
| 多来源同时失败 | `LxUnifiedSearchEngineTest.allSourcesFailureReportsAllSourcesFailedAndPreservesPerSourceErrors` | PASS |
| 单一来源超时隔离 | `LxUnifiedSearchEngineTest.singleSourceTimeoutIsIsolatedAndDoesNotBreakOtherSources` | PASS |
| 重复结果去重 | `LxUnifiedSearchEngineTest.deduplicatesDuplicatesWhilePreservingSameTitleDifferentVersions` | PASS |
| 同名不同版本歌曲保留 | `LxUnifiedSearchEngineTest.deduplicatesDuplicatesWhilePreservingSameTitleDifferentVersions`（Original / Live / DJ / Remix / Instrumental） | PASS |
| 杰翔搜索不可用（与公共搜索解耦） | `LxUnifiedSearchEngineTest.jiexiangPlaybackOnlyJsSourceIsExcludedFromPublicSearchWithoutBlockingCatalog` + `LxJiexiangContractTest.recognizesJiexiangMetadataAndEnforcesPlaybackOnlyCapabilities` | PASS |
| 杰翔优先与解析失败后的四级回退 | `LxPlaybackPriorityTest.jiexiangScriptIsPrioritizedAheadOfOtherEnabledJsSources` + `LxPlaybackPriorityTest.fourTierPlaybackPriorityFallsBackCleanlyAfterJiexiangFailure` | PASS |
| 歌曲 ID 映射错误拦截 | `LxPlaybackPriorityTest.rejectsCrossPlatformSongIdReuseAndCorruptedMetadata` | PASS |
| 四分类并发与分页（含网易云目录搜索） | `LxUnifiedSearchEngineTest.multiSourceArtistsAlbumsPlaylistsAndPaginationWorkEndToEnd` + `NeteaseCatalogSearchTest` + `LxSearchUiSupportTest` | PASS |
| 搜索建议多源回退与搜索历史 | `LxUnifiedSearchEngineTest.suggestionsFallBackAcrossPlatformsAndHistoryDeduplicates` + `LxSearchUiSupportTest.suggestionPlatformOrderRespectsPrimaryAndFallbackPool` | PASS |

### 4.3 验证边界说明

- 以上全部构建、补丁应用（`bash build.sh prepare`）、签名校验、全量 JVM 单元测试及 AndroidTest 编译均在无头 Linux 环境中完成验证。
- 本环境无物理 Android 真机与 KVM，**未宣称已执行真机触控交互或在线外网音频直链播放实测**；建议合入前在真机上导入 `杰翔聚合音源` 实测在线搜索与四级回退播放链路。
