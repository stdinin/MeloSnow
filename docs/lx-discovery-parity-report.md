# MeloSnow 公共音乐目录与发现体系对齐 LX Music 验收报告

- **开发分支**：`feat/lx-discovery-parity`
- **拉取请求**：PR #10（`https://github.com/stdinin/MeloSnow/pull/10`）
- **基线提交**：`origin/main`（`9051da2`）
- **参考上游**：
  - `lyswhut/lx-music-mobile`（`c7ea485`）`src/utils/musicSdk/{wy,tx,kw,kg,mg}/{songList,leaderboard,hotSearch,index}.js`
  - `lyswhut/lx-music-desktop`（`84b4638`）`src/renderer/utils/musicSdk/{wy,tx,kw,kg,mg}/`

---

## 一、五平台公共发现能力对照矩阵（MeloSnow vs LX Music）

> 说明：所有标记为「匿名公开」的目录均不读取平台登录态或用户 Cookie，不依赖第三方 JS 播放音源，并与私人收藏/资料库严格隔离。上游 `lx-music-mobile` / `lx-music-desktop` 未导出的接口如实标记为「上游无此公开接口」，**未做任何虚构**。

| 发现能力 | 网易云 (`wy`) | QQ 音乐 (`tx`) | 酷我 (`kw`) | 酷狗标准版 (`kg`) | 酷狗概念版 (`kg-lite`) | 咪咕 (`mg`) |
|---|---|---|---|---|---|---|
| **推荐歌单（首页/广场）** | ✅ 匿名公开 (`LxWyCatalog` `/api/personalized/playlist`) | ✅ 匿名公开 (`LxQqCatalog` `PlaylistSquare.GetRecommendWhole`) | ✅ 匿名公开 (`LxKuwoCatalog` `getRcmPlayList`) | ✅ 匿名公开 (`LxKugouCatalog` `getSpecial`) | ✅ 匿名公开（复用 `LxKugouCatalog`，标记 `KugouLite` ID） | ✅ 匿名公开 (`MiguDiscoveryProvider` `playlist-square-recommend/v1.0`) |
| **歌单分类目录** | ✅ 匿名公开（沿用发现页内置分类） | ✅ 匿名公开 (`get_all_categories`) | ✅ 匿名公开 (`getTagList`) | ✅ 匿名公开 (`getSpecial?is_smarty=1`) | ✅ 匿名公开（`KugouLiteProvider` 实现 `PagedPlaylistDiscovery`） | ✅ 匿名公开 (`musiclistplaza-taglist/release`) |
| **分类歌单分页 + 跨页去重** | ✅ 支持（`/api/playlist/list` `offset` 分页 + 跨页 `distinctBy`，单页类目守卫） | ✅ 支持 (`DiscoveryPageLoader` + `distinctBy`) | ✅ 支持 (`pn`/`rn` 分页 + 负数消化单页守卫) | ✅ 支持 (`p` 分页 + `DiscoveryPageLoader`) | ✅ 支持 (`p` 分页 + `DiscoveryPageLoader`) | ✅ 支持 (`pageNo`/`pageNumber` 分页 + 跨页去重) |
| **空态/异常保留分类栏** | ✅ 保留分类导航与重试 | ✅ 保留分类导航与重试 | ✅ 保留分类导航与重试 | ✅ 保留分类导航与重试 | ✅ 保留分类导航与重试 | ✅ 保留分类导航与重试 |
| **公开歌单详情与歌曲分页** | ✅ 匿名公开 (`/api/v3/playlist/detail`) | ✅ 匿名公开 (`uniform_get_Dissinfo`，`TX_PUBLIC` 隔离) | ✅ 匿名公开 (`pl.svc`，`KW_PUBLIC` 隔离) | ✅ 匿名公开 (`special/single`，`KG_PUBLIC` 隔离) | ✅ 匿名公开（`KG_PUBLIC` 路由至 `LxKugouCatalog`，私人歌单留在 `KugouLiteApiClient`） | ✅ 匿名公开 (`playlist/song/v2.0` + 容错元数据增强) |
| **榜单目录** | ✅ 匿名公开 (`/api/toplist`) | ✅ 匿名公开 (`Toplist.GetAll`) | ✅ 上游内置榜单清单（16 榜，`kwBoards`） | ✅ 匿名公开 (`api/v5/rank/list`) | ✅ 匿名公开（`KugouLiteProvider` 实现 `RankingCatalogCapability`） | ✅ 上游内置榜单清单（10 榜，`chartCatalog`，离线可见） |
| **榜单歌曲** | ✅ 匿名公开（走歌单详情） | ✅ 匿名公开 (`Toplist.GetDetail`) | ✅ 匿名公开 (`kbangserver.kuwo.cn/ksong.s`) | ✅ 匿名公开 (`api/v3/rank/song`) | ✅ 匿名公开 (`api/v3/rank/song`，`KugouLite` 曲目解析) | ✅ 匿名公开 (`querycontentbyId.do`，单次全量返回并防止重复翻页) |
| **热门搜索词** | ✅ 匿名公开 (`/api/search/chart/detail`) + 5 分钟 TTL 缓存 | ✅ 匿名公开 (`GetHotkeyForQQMusicPC`) + 5 分钟 TTL 缓存 | ✅ 匿名公开 (`hotword.kuwo.cn`) + 5 分钟 TTL 缓存 | ✅ 匿名公开 (`gateway.kugou.com/hot_tab`) + 5 分钟 TTL 缓存 | ✅ 匿名公开（映射至 `kg` 公共热搜 + 5 分钟 TTL 缓存） | ✅ 匿名公开 (`jadeite.migu.cn/hotword`，仅保留 `song`) + 5 分钟 TTL 缓存 |
| **专辑详情与关联曲目** | ✅ 匿名可用 (`LxWyCatalog.album` / `NeteaseCollectionDetailsClient`) | ✅ 匿名公开 (`GetAlbumSongList`) | ✅ 匿名公开 (`stype=albuminfo`) | ✅ 匿名公开 (`api/v3/album/song`) | ✅ 匿名公开（数字专辑 ID 走 `LxKugouCatalog`，其余回退） | ⛔ 上游无此公开接口（`lx-music-mobile/mg/index.js` 未导出 `album`） |
| **歌手详情与关联曲目** | ✅ 匿名可用（`/api/v1/artist/{id}`；专辑列表接口失败已容错隔离，不阻断热门歌曲） | ✅ 匿名公开 (`GetSingerSongList`) | ✅ 匿名公开 (`stype=artist2music`) | ✅ 匿名公开 (`api/v5/singer/song`) | ✅ 匿名公开（数字歌手 ID 走 `LxKugouCatalog`，其余回退） | ⛔ 上游无此公开接口（`lx-music-mobile/mg/index.js` 未导出 `artist`） |
| **公共目录与登录/私人库解耦** | ✅ 发现页匿名请求，私人收藏/点赞保留在登录路径 | ✅ 无 Cookie `qqGuestClient` + `TX_PUBLIC` 守卫 | ✅ 无 Cookie + `KW_PUBLIC` 守卫 | ✅ 无 Cookie + `KG_PUBLIC` 守卫 | ✅ 公开发现不读取 `KugouSession`，不交叉使用标准版 ID，VIP/私人库保留在 `KugouLiteApiClient` | ✅ 无 Cookie + 严格拒绝任何带 `privateLibraryScope` 的歌单 |

---

## 二、本次分支核心改动与提交记录

1. `2d9b598` — **Add anonymous Migu playlist discovery**
   - 新增 `MiguDiscoveryProvider`（匿名推荐歌单、标签分类、按分类分页歌单、公开歌单详情），通过 `patches/90-migu-public-playlists.patch` 接入现有发现页而不影响全局音源或登录状态。
2. `5af1597` — **Add Migu public chart catalog and tracks**
   - 对齐 LX 上游 10 个咪咕榜单内置清单与 `querycontentbyId.do` 榜单曲目解析；推荐接口异常时榜单入口仍可用（`patches/91-migu-public-rankings.patch`）。
3. `9801005` — **Paginate public playlists without losing category navigation**
   - 引入 `DiscoveryPages` / `DiscoveryPageLoader` 与 `PagedPlaylistDiscovery`；空态/失败态保留分类栏并支持续页与跨页去重（`patches/92-page-public-discovery-playlists.patch`）。
4. `f79bfcc` — **Show LX public hot search terms in existing search UI**
   - 新增 `LxHotSearchCatalog` 与 `LxHotSearchSection`，在现有搜索页复用原组件展示五平台匿名热搜词（`patches/93-lx-hot-search.patch`）。
5. `5888198` — **feat(discovery): route KugouLite public catalog through anonymous LX catalog**
   - 将 `LxKugouCatalog` 按 `MusicSource` 参数化（支持 `Kugou` 与 `KugouLite`，默认 `Kugou` 保持 100% 兼容）。
   - 通过 `patches/94-kugou-lite-public-discovery.patch` 使 `KugouLiteProvider` 实现 `PlaylistCatalogCapability`、`PagedPlaylistDiscovery` 与 `RankingCatalogCapability`，全部公共发现/榜单/专辑/歌手/公开歌单详情走匿名 `LxKugouCatalog` + `KugouLiteParsing::parseTrack`，彻底消除对 `KugouSession` 的不必要依赖，并严格隔离私人歌单与标准版 ID。
   - 新增 `LxKugouLiteDiscoveryTest` 回归测试。
6. `e1689ba` — **feat(discovery): add hot search TTL cache, KugouLite hot search, and NetEase category pagination**
   - 为 `LxHotSearchCatalog` 增加 5 分钟 TTL 内存缓存（仅缓存非空成功结果、绝不缓存错误或空结果，支持强制重试与畸形 JSON 保护）。
   - 在 `LxHotSearchSection` 补齐 `MusicSource.KugouLite` 映射与 10 秒超时保护。
   - 在 `LxWyCatalog` 新增 `playlistsPage(category, page, size)`（真实解析 `total`/`more`，并为 `排行榜`/`推荐歌单`/`精品歌单` 增加单页守卫），通过 `patches/95-netease-public-discovery-pagination.patch` 接入 `NeteaseLibraryClient.explorePlaylistsPage` 与 `NeteaseExploreDataScreen` 的匿名加载及 `onLoadMore` 跨页去重。
   - 扩充 `LxHotSearchCatalogTest` 与 `LxWyCatalogTest` 回归用例。
7. `70a67a0` — **fix(discovery): harden error, empty-payload, and partial-failure resilience across Migu/NetEase/QQ/Kuwo**
   - 修复 `MiguDiscoveryProvider` 中 `contentItemList` 长度不足 2 时可能越界崩溃的缺陷，并对 `playlistDetail` 的副站元数据请求（`c.musicapp.migu.cn`）做故障隔离（超时/失败回退卡片摘要，不阻断歌曲列表展示）。
   - 通过 `patches/96-netease-artist-detail-resilience.patch` 对 `NeteaseCollectionDetailsClient.artistDetail` 中的 `/api/artist/albums/{id}` 请求做故障隔离，避免专辑列表接口失败导致歌手页和热门歌曲整体失败。
   - 统一将 `LxQqCatalog`、`LxKuwoCatalog`、`LxKugouCatalog`、`LxHotSearchCatalog` 中的 `JSONException` 与空节点安全转换为 `IOException` 或空列表。
   - 新增 `LxDiscoveryResilienceTest` 并扩充 `MiguDiscoveryProviderTest`。

---

## 三、测试与验收结果

### 3.1 本地自动化测试（`70a67a0`）

| 检查项 | 命令 | 结果 |
|---|---|---|
| 补丁与源码合成 | `bash build.sh prepare` | ✅ 通过（00–96 全部补丁无冲突应用） |
| 签名流水线回归 | `bash tools/test-signing.sh` | ✅ 通过（`Signing configuration regression passed.`） |
| 全量 JVM 单元测试 | `:app:testDebugUnitTest` | ✅ **386 suites / 1793 tests：1788 passed，0 failed，0 errors，5 skipped** |
| AndroidTest 编译检查 | `:app:compileDebugAndroidTestKotlin` | ✅ 通过 |

关键新增与更新的发现专项测试套件：
- `MiguDiscoveryProviderTest`（推荐/分类/分页/榜单/详情/短节数组/元数据超时容错/私人歌单隔离）
- `LxKugouLiteDiscoveryTest`（酷狗概念版匿名发现/KugouLite ID 标注/标准版 ID 拒绝/私人歌单隔离/畸形 JSON 容错）
- `LxHotSearchCatalogTest`（五平台匿名热搜/5 分钟 TTL 缓存命中与过期/错误与空态不缓存/酷狗概念版映射/畸形 JSON 容错）
- `LxWyCatalogTest`（网易云分类分页 `offset`/`more`/`total`、单页类目守卫、空热搜容错）
- `DiscoveryPagesTest`（跨页去重、重叠页保序、无进展终止）
- `LxDiscoveryResilienceTest`（网易云匿名歌手详情与专辑接口局部失败容错、QQ/酷我畸形 JSON 与空分类容错）

### 3.2 约束核查

- ✅ 严格复用现有弥乐 / MeloSnow UI 组件（`MeloXExploreLayout`、`SearchScreen` 热搜区），未做无关视觉重构。
- ✅ 未修改综合搜索引擎（`LxUnifiedSearch*`）、播放引擎、APK 固定签名、收藏导入及平板布局核心模块。
- ✅ 公共目录与私人收藏/登录态完全解耦，未虚构上游不支持的接口（咪咕专辑/歌手详情明确标注为上游无此公开接口）。

### 3.3 实机待验收项（当前云端环境无 ADB 真机，如实标注）

以下项目需在连接 Xiaomi 13 / Redmi Pad Pro 真机后进行人工确认（自动化测试不替代真机验收）：
1. 真实网络下逐平台切换发现页分类、滚动触发续页加载与弱网重试的视觉/滚动手感。
2. 酷狗概念版未登录状态下进入发现页浏览推荐歌单、分类、榜单及点击歌单/专辑/歌手详情页。
3. 咪咕音乐发现页入口在手机竖屏与平板横屏下的分类切换、榜单切入与返回路径。
4. 五平台热搜词点击填充搜索框与 5 分钟缓存命中后的二次打开响应体验。
