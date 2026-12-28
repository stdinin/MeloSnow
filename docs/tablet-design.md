# Android 平板布局与验收

界面沿用 MeloX 的 Compose 页面、主题及播放器。分栏以应用内容区的 dp 为依据。竖屏，以及容纳不下两栏的窗口，沿用原单栏页面。支持分栏的窗口可在两个栏位之间拖动手柄。TalkBack 也可通过手柄的进度操作调整宽度。

## 页面布局

| 页面 | 横屏表现 |
| --- | --- |
| 首页 | 保留左栏发现内容和滚动位置。右栏使用原有歌单和推荐列表，进入详情时左栏不缩退。 |
| 搜索 | 左栏保留查询、分类和结果。右栏显示已选分类或详情，原返回逻辑负责逐层关闭。 |
| 资料库 | 左栏保留原分类与列表，右栏复用 Sonify/MeloX 详情。歌单与专辑的卡片详情使用同一份 Compose 内容在覆盖层和右栏间切换。 |
| 歌单、专辑 | 两页共用 MeloX 曲目详情。宽度足够时沿用双列曲目，窄栏与较大系统字号改为一列。 |
| 歌手 | 保留 Sonify 歌手页，封面和横纵布局按右栏实际尺寸选择。进入专辑时，返回仍回到歌手。 |
| 播放 | 左栏固定显示现有封面、标题、艺人和控制区，右栏默认显示歌词，可切换到现有队列。拖动时，封面和控件使用同一计算结果。 |

主界面横屏分栏要求至少 840dp 宽、420dp 高，栏宽限制为至少 360dp。播放页平板分栏使用 MeloX Expanded 宽度和 Medium 高度，至少 840 × 480dp。播放页的普通平板分栏可拖动，每栏至少 320dp。两处宽度分别保存。应用设置里的分屏开关仍有效。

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

## 设备验收与截图

下列宽高是自动化几何测试的代表尺寸。实际设备密度、系统栏和分屏会改变内容区的 dp。

| 环境 | 验收与截图内容 |
| --- | --- |
| Xiaomi 13 竖屏 | 首页、搜索、播放都沿用原单栏；检查搜索键盘、手势返回及迷你播放器。 |
| Xiaomi 13 横屏 | 检查现有横屏单栏、挖孔、系统导航栏以及收起播放器。 |
| Redmi Pad Pro 横屏 | 分别打开首页详情、搜索分类、资料库歌单、专辑、歌手、播放器；拖动手柄并截图，分别记录歌词和队列。 |
| Redmi Pad Pro 竖屏 | 确认显示单栏，在歌单筛选和播放过程中往返横屏，记录曲目、进度和返回位置。 |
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
