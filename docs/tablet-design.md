# Android 平板布局与验收

界面沿用 MeloX 的 Compose 页面、主题及播放器。分栏以应用内容区的 dp 为依据。竖屏，以及容纳不下两栏的窗口，沿用原单栏页面。支持分栏的窗口可在两个栏位之间拖动手柄。TalkBack 也可通过手柄的进度操作调整宽度。本轮平板适配未引入折叠侧边栏，继续沿用现有 Dock 与可拖拽的列表-详情分栏壳层。

## 页面布局

| 页面 | 横屏表现 |
| --- | --- |
| 首页 | 保留左栏发现内容和滚动位置。右栏使用原有歌单和推荐列表，进入详情时左栏不缩退。 |
| 搜索 | 左栏保留查询、分类和结果。右栏显示已选分类或详情，原返回逻辑负责逐层关闭。 |
| 资料库 | 左栏保留原分类与列表，右栏复用 Sonify/MeloX 详情。歌单与专辑的卡片详情使用同一份 Compose 内容在覆盖层和右栏间切换。 |
| 歌单、专辑 | 两页共用 MeloX 曲目详情。宽度足够时沿用双列曲目，窄栏与较大系统字号改为一列。宽版式按所在 pane 是否达到 600dp 判定，不再读取整窗宽度。 |
| 歌手 | 保留 Sonify 歌手页，封面和横纵布局按右栏实际尺寸选择。进入专辑时，返回仍回到歌手。 |
| 播放 | 平板横屏采用 AM++ 参考几何，只参考布局和比例：左栏固定占 44%，放 150dp 紧凑控制栈与大封面，左下为输出按钮，右下为歌词/队列切换按钮。右栏歌词按可用宽度调整字号、渐隐与焦点行；暂停时不缩小封面，双栏首次打开时歌词即处于激活状态。该布局与列表分屏设置解耦。 |
| Sonify 首页、本地播放列表、资料库与搜索推荐 | `catalogColumns > 1`（平板且 pane 达到 600dp，含横屏与宽竖屏：Medium 3 列，Expanded 4 列）时改为等宽网格：首页歌单栏与搜索热门歌单按列数换行，资料库入口铺成瓦片，本地音乐「播放列表」页切成方形封面网格，字母索引按 `1 + target / columns` 定位到行。其余窗口（含手机、窄分栏与车机）保持原 `LazyRow`、pager 与 80dp 行；在线歌单列表页保持单列。 |

主界面横屏分栏要求至少 840dp 宽、420dp 高，栏宽限制为至少 360dp，栏宽单独保存，应用设置里的分屏开关对它仍然有效。播放页不属于这套分栏：平板横屏（横屏、至少 600 × 440dp、宽高比低于 1.95:1）采用左栏固定 44% 的参考几何，不受分屏开关影响；平板上的其余窗口沿用原播放页，车机仍走原双栏逻辑。

## 修改清单

| 提交 | 文件 |
| --- | --- |
| 823b281 | `patches/74-resizable-tablet-shell.patch` 调整 MeloXApp、分栏布局、导航与迷你播放器定位及原定位测试。Overlay 新增 `MeloSnowTabletPanes.kt`、`MeloXPaneDivider.kt`、对应 JVM 测试及中英文手柄资源。 |
| 60635f9 | `patches/75-tablet-home-detail.patch` 调整首页和发现页的详情动画。 |
| 0245fce | `patches/76-tablet-search-detail.patch` 调整搜索页详情与列表的布局。 |
| 1f5911c | `patches/77-tablet-player-panes.patch` 调整播放器场景、共享封面、窗口门槛和几何测试，并更新 Overlay 窗口策略测试。 |
| 1cce593 | `patches/78-tablet-track-details.patch` 调整歌单和专辑曲目密度。 |
| 3719582 | `patches/79-tablet-library-rotation.patch` 复用资料库卡片详情的可移动内容。 |
| 0191181 | `patches/80-tablet-artist-pane.patch` 让歌手页以右栏尺寸推导版式。 |
| d0bee4b | `patches/81-tablet-short-player-window.patch` 让封面按可用高度收缩，并验证控制区不会被封面挤出可视区。 |
| 6075474 | `patches/82-tablet-dock-anchor.patch` 让窄横屏的迷你播放器沿用单栏停靠高度。 |
| 本次 PR | `patches/118-tablet-reference-window-policy.patch` 在 `MeloXWindowInfo` 新增 `catalogColumns` 与 `referenceTabletPlayer`，让全屏播放页按参考几何判定并与分屏开关解耦。 |
| 本次 PR | `patches/119-tablet-reference-player.patch` 移植 AM++ 平板横屏双栏播放页参考几何（44% 左栏、150dp 紧凑控制栈、大封面、走带随机/循环、左下输出钮并保留 0.8.1 耳机名称与高亮、右下歌词/队列/插件切换钮、左栏小白条、右栏自适应歌词、`lyricsActive` 与暂停不缩封面修复）并更新对应几何单测与 `MeloXTabletReferenceLayoutTest`。 |
| 本次 PR | `patches/120-tablet-sonify-search-columns.patch` 让 Sonify 首页歌单栏、本地播放列表、资料库入口与搜索推荐按 `catalogColumns` 切列，专辑与在线歌单详情改按 pane 宽度判定。 |

## 设备验收与截图

下列宽高是自动化几何测试的代表尺寸。实际设备密度、系统栏和分屏会改变内容区的 dp。

| 环境 | 验收与截图内容 |
| --- | --- |
| Xiaomi 13 竖屏 | 首页、搜索、播放都沿用原单栏；检查搜索键盘、手势返回及迷你播放器。 |
| Xiaomi 13 横屏 | 检查现有横屏单栏、挖孔、系统导航栏以及收起播放器。 |
| Redmi Pad Pro 横屏 | 分别打开首页详情、搜索分类、资料库歌单、专辑、歌手、播放器；拖动手柄并截图，分别记录歌词和队列；检查播放页左下输出按钮（含已连耳机名称）、右下歌词/队列切换、暂停不缩封面与首次展开歌词即激活。 |
| Redmi Pad Pro 竖屏 | 确认主壳层为单栏（不出现列表-详情双栏）、首页/搜索/资料库/本地播放列表在 ≥ 600dp 宽竖屏按 `catalogColumns` 网格展示，在筛选和播放过程中往返横屏，记录曲目、进度和返回位置。 |
| 分屏及多窗口 | 在约 840dp 宽度两侧调整窗口；再打开键盘、将字体调大，检查可见区域、文本和可点击目标。 |
| 播放与返回 | 使用本地授权测试音频，切歌、拖动进度、滚动歌词、操作队列，旋转后对比当前曲目与进度。再按一次返回收起播放器，检查原页。 |

设备正确显示上述页面后，可用 `adb -s SERIAL exec-out screencap -p > tablet-landscape-library.png` 保存截图。截图应使用测试资料库和本地授权素材，避免暴露个人数据。

## 当前验证边界

已运行生成树检查 `bash build.sh prepare`。在本地提取纯 Kotlin 几何函数，使用 Compose 的尺寸类型运行了 35 项 JUnit 测试，覆盖窗口尺寸、拖动边界、导航栏位置、播放器封面与控件预算。此结果只针对几何计算。代码提交 6075474 已通过 Android 编译和 JVM 回归。[QA #119](https://github.com/stdinin/MeloSnow/actions/runs/52224256455) 共 367 份报告，1,713 项通过、5 项跳过、0 项失败。旧发布脚本无法识别 Build-Tools 37 的签名输出，所以这次没有发布 APK。目标设备未连接，截图、系统栏和键盘效果、TalkBack、帧率以及播放旋转连续性等待设备验收。当前主要风险在切换分栏时的手势和过渡，以及大字号下播放器控制区的高度。

[Android #121](https://github.com/stdinin/MeloSnow/actions/runs/52224871338) 在 53dcdbc 上使用新发布流程完成。该提交包含全部上述平板代码。367 份报告共 1,713 项通过、5 项跳过、0 项失败。[debug 构建归档](https://github.com/stdinin/MeloSnow/actions/runs/52224871338/artifacts/18022286994) 的 SHA-256 与 GitHub 一致。arm64 与通用 APK 均通过归档完整性检查，尚未在目标设备试装。

| APK | SHA-256 |
| --- | --- |
| arm64 debug | ee5aa3240ef9ed8b5cff2d27c90a097304fff4c8e12d60a25a91f265d811d67f |
| universal debug | 3b565697d6b07d4e60507510021b151a3dc46e1d0c7eec7e4bb0dab0c5a54fd6 |

本次 R2 适配（`118`/`119`/`120` 号补丁及 Overlay 新增/更新的平板测试）已基于 `0de9631` 完成从零构建的 `bash build.sh prepare` 与 `bash build.sh test` 全量 JVM 单元测试验证（共 420 个套件、1,929 项测试，0 失败、0 错误、5 跳过；其中 `MeloXDeviceProfileTest`、`MeloSnowTabletWindowPolicyTest`、`MeloSnowDeviceCompatibilityMatrixTest`、`MeloXTabletLandscapeLayoutTest`、`MeloXTabletReferenceLayoutTest` 全部通过），实机渲染截图、手势交互与旋转连续性仍待实体平板验收。
