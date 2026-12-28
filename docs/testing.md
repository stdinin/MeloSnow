# MeloSnow 验证记录 · 2026-12-27

## P1、P2、P3 集成验证

[代码 ad9f109](https://github.com/stdinin/MeloSnow/commit/ad9f1092a656ddbe474abbbfd11757d5e52cc72f) · [构建 #66](https://github.com/stdinin/MeloSnow/actions/runs/52122618796)

- testDebugUnitTest 与 assembleDebug 均成功。347 份 JUnit XML 共 1635 项，1630 项通过，5 项跳过，失败和错误为 0。跳过的测试类为 JapaneseG2pGoldenTest、PackagedLoginTest、PluginManagerTest、QQMusicRichLyricsIntegrationTest、BsPatchTest。
- 咪咕目录、公开歌词、收藏导入、收藏分页、录音匹配、播放策略及统一收藏合并均有离线回归用例。未用真实账号、音源脚本和 Android 设备完成端到端验证。
- GitHub 构建归档的 SHA-256 与下载文件一致，归档与内部 APK 通过 ZIP 完整性检查。arm64 调试包为 69122867 字节，SHA-256 为 `26e5bcd6df50190c49fcce7c5fb4f2a0683aa62e659c7d4b46939289dfcf8985`。
- 从 APK v2 签名块中读取的签名证书与 16d860f 调试包不同。同包名不能直接覆盖安装，卸载会丢失本机数据。尚未配置固定签名。

## 先前集成

| 代码 | 构建 | 通过 | 跳过 | 失败或错误 |
| --- | --- | ---: | ---: | ---: |
| 37a8ca4 · QQ 目录与播放顺序 | [#23](https://github.com/stdinin/MeloSnow/actions/runs/52111298273) | 1592 | 5 | 0 |
| 3cb16cc · 本机导入、发现分类与公开歌单 | [#31](https://github.com/stdinin/MeloSnow/actions/runs/52112636958) | 1600 | 5 | 0 |
| [921de89](https://github.com/stdinin/MeloSnow/commit/921de8936ec5ffa472dfb7e28feaed7469fe9282) · 批次恢复、录音匹配与元数据 | [#37](https://github.com/stdinin/MeloSnow/actions/runs/52113603581) | 1608 | 5 | 0 |

第 37 次构建已完成 testDebugUnitTest 和 assembleDebug。下载 debug-results 后检查了 ZIP 和内部 APK 的完整性。共 343 份 JUnit XML，1613 项。跳过项来自 JapaneseG2pGoldenTest、PackagedLoginTest、PluginManagerTest、QQMusicRichLyricsIntegrationTest 和 BsPatchTest。

- 目录覆盖 29 项，含网易云 4 项、酷我 6 项、酷狗 5 项、QQ 音乐 11 项、多平台歌曲搜索 3 项。播放策略和匹配 9 项，本机导入 7 项。以上 45 项均通过。
- ZIP 的 SHA-256 与 GitHub 返回的摘要一致，为 `1ee1a8c914aa41e5b05ed039f8d932f4ba89374e2e1b33eb7258b038526188fe`。
- app-arm64-v8a-debug.apk 共 69,061,335 字节，SHA-256 为 `015ece015de36bee032124a4d8e7f488286eabbc54e8c0a9744940335a051fa7`。构建使用调试签名，跨构建覆盖安装未验证。
- 同一分支继续推送时，排队中的较早构建可能被替换。这里只列实际通过且已解包检查的构建。

## 真机待验收

1. 安装调试版，用各平台的公开查询检查搜索分组、分页、同名作品、分类切换、歌词和封面。核对范围见[目录说明](catalog.md)。
2. 用本人有权使用的账号依次导入同名歌单、空歌单、跨页大歌单和含重复项的歌单。中途切换账号、停止以及重启应用，确认旧副本可读，未完成任务只在原账号出现。重新导入后检查数量、排序和封面。
3. 在本地歌单页搜索副本，测试左滑取消及确认移除。检查原平台与统一收藏不变，且退出登录后仍可读取保留的副本。
4. 用获授权的脚本和测试媒体验证原平台命中、跨平台同名歌曲、不同版本、优先源失败、音质上限、快速切换、拖动和后台通知。初始化和模拟响应无法证明实际播放可用。
5. 检查手机、平板分栏、横竖屏切换及返回栈。当前沿用宿主页面，未完成全量设备验收。

## 早期构建

验证代码 [1f5cf3c](https://github.com/stdinin/MeloSnow/commit/1f5cf3c0a2783b5cf17644506922976f94a4e369) · [GitHub Actions](https://github.com/stdinin/MeloSnow/actions/runs/52106099516)

- 原版 MeloX 的 [baseline](https://github.com/stdinin/MeloSnow/actions/runs/52103837816/job/161110781457) 完成 testDebugUnitTest、assembleDebug。早期运行有 Java heap space 错误。现已将 GitHub Actions 的堆上限设为 4 GB，分别运行单测和打包。
- 弥雪构建两个步骤均成功。下载 debug-results 后验证 ZIP 及内层 APK 压缩完整性，统计 338 个 JUnit XML 文件。1578 项中通过 1573 项，跳过 5 项，失败和错误均为 0。
- 新增 LxWyCatalogTest 4 项、LxSongSearchTest 2 项、MeloSnowLxPolicyTest 4 项全部通过。修复早期的占位歌词和请求失败回退后，原有 NeteaseLyricsFallbackTest 5 项通过。未移除原有用例。
- 跳过项分别来自 JapaneseG2pGoldenTest、PackagedLoginTest、PluginManagerTest、QQMusicRichLyricsIntegrationTest、BsPatchTest。未据此认定在线请求通过。
- app-arm64-v8a-debug.apk 为调试版，68989303 字节。SHA-256 为 7a800336ab99dd97fbfd05f5f53dfea664597cacb5bab965515a756fa2cef166。构建机调试签名不保证跨运行覆盖安装，未配置固定发布签名。

### 酷我搜索元数据回归

新增 LxKuwoSearchMetadataTest 的七项离线用例，覆盖公开请求参数、UTF-8 与引号、有限重试、空页、歌手和专辑字段、音质提示。测试均使用合成响应；未请求真实音频。补丁应用检查通过，JVM 与 APK 构建结果以关联的 Android 工作流为准。

### 酷狗搜索元数据回归

新增 LxKugouSearchMetadataTest 三项离线用例，覆盖父子分组隔离、正数 ID 回退、专辑名称及多音质标识序列化与接口结构。补丁应用及差异检查通过；JVM 测试与 APK 构建结果以关联的 Android 工作流为准。

### QQ 音乐歌曲搜索回归

新增 LxQqSearchMetadataTest 七项离线用例，覆盖公开签名固定向量、请求参数、限定节点切换、有限重试、空结果、专辑及封面回退、音质数组。补丁应用及差异检查通过；实际 JVM 与 APK 构建结果以关联 Android 工作流为准。

### 网易云搜索回归

新增 LxNeteaseSearchMetadataTest 四项离线用例，覆盖后续页占位总数、真实空页、替代响应结构、JSON null、同 ID 去重、音质提示以及目录数据。补丁应用及差异检查通过；实际 JVM 与 APK 构建结果以关联 Android 工作流为准。

### 咪咕搜索回归

LxMiguCatalogTest 增加两项合成响应测试，覆盖封面正常化、缺失字段、音质格式及歌词地址的元数据序列化。补丁应用及差异检查通过；实际 JVM 与 APK 构建结果以关联 Android 工作流为准。

### 搜索分页、排序与查询范围回归

新增六项离线测试，覆盖来源末页跳过、查询及来源范围变化、返回旧页、失败后重试、原始名次打平和咪咕前缀。补丁应用与差异检查通过；尚未进行 Compose 真机交互验证，实际 JVM 与 APK 构建结果以关联 Android 工作流为准。

### LX musicInfo 合成数据回归

新增 LxNativeMusicInfoTest 两项用例，覆盖原生标识与封装标识分离、合唱歌手、咪咕音质和歌词地址参数。补丁应用及差异检查通过。未运行第三方脚本或请求真实媒体；实际 JVM 与 APK 构建结果以关联 Android 工作流为准。

### LX 运行环境与双语歌词回归

新增纯 JVM 加密/Base64、脚本识别、双语歌词合成用例与 Android 设备 JNI 互操作用例。补丁应用和差异检查通过；通过 Node 的 ArrayBuffer 模拟回调检查字节桥、高位字节、切片及二进制回调，但该模拟不等同 QuickJS/JNI 真机验证。Android JVM/APK 构建结果以关联 Android 工作流为准，设备用例仍待执行。未加载实际第三方脚本或音乐。

## 2026-12-28 · LX 搜索与运行时集成验证

以下八个提交分别在 GitHub Actions 完成 `testDebugUnitTest` 和 `assembleDebug`，验证通过后按顺序快进 main，每次重新读取远端提交号。当前验证的是代码提交 `4668ab2`。

| 功能 | 提交 | Android CI | 结果 |
| --- | --- | --- | --- |
| 酷我 | [f0650ee](https://github.com/stdinin/MeloSnow/commit/f0650ee2d59a1fd7274ce924cf6f1733f705b90f) | [#73](https://github.com/stdinin/MeloSnow/actions/runs/52135225943) | 通过 |
| 酷狗 | [07bc0d2](https://github.com/stdinin/MeloSnow/commit/07bc0d201fd687d179d656b4912a19672aef1b9a) | [#74](https://github.com/stdinin/MeloSnow/actions/runs/52135618984) | 通过 |
| QQ 音乐 | [1b3f2d9](https://github.com/stdinin/MeloSnow/commit/1b3f2d960cb26e806a47d4ede9e4c64d8714dddf) | [#75](https://github.com/stdinin/MeloSnow/actions/runs/52136094083) | 通过 |
| 网易云 | [8ca8a09](https://github.com/stdinin/MeloSnow/commit/8ca8a0914589de162c998771f92a038c08a6e0d1) | [#76](https://github.com/stdinin/MeloSnow/actions/runs/52136219078) | 通过 |
| 咪咕 | [1c65aca](https://github.com/stdinin/MeloSnow/commit/1c65aca90c19cbf6607808049d1628eb39ba0a46) | [#77](https://github.com/stdinin/MeloSnow/actions/runs/52136310034) | 通过 |
| 分页排序 | [79174e6](https://github.com/stdinin/MeloSnow/commit/79174e67382f280f82081e7260081028375f1324) | [#78](https://github.com/stdinin/MeloSnow/actions/runs/52136444401) | 通过 |
| musicInfo | [84872e6](https://github.com/stdinin/MeloSnow/commit/84872e6cc7f125c678053a8d2707095cd35e9e47) | [#79](https://github.com/stdinin/MeloSnow/actions/runs/52136514459) | 通过 |
| 运行时 | [4668ab2](https://github.com/stdinin/MeloSnow/commit/4668ab20fd92a6e8dc20449a14f4558856bf1447) | [#80](https://github.com/stdinin/MeloSnow/actions/runs/52136648875) | 通过 |

最终 [构建 #80](https://github.com/stdinin/MeloSnow/actions/runs/52136648875) 的 debug-results 已下载检查：359 份 JUnit XML，共 1679 项，1674 通过、5 跳过、0 失败、0 错误。跳过项仍为 JapaneseG2pGoldenTest、PackagedLoginTest、PluginManagerTest、QQMusicRichLyricsIntegrationTest、BsPatchTest；本轮新增及扩展的搜索与运行时测试全部通过。

- 归档 SHA-256 与 GitHub 摘要一致：`addb205877131a3ecfcfc8da3860a8c9cfcbf86c2fffed4d52307ab1bfd9afe0`；ZIP 及内层 APK 完整性检查通过。
- arm64 debug APK 为 69,166,111 字节，SHA-256 `f2f3250fc7aa86662533b3235b8d64cb96035692a9e42491d324c5b2ff5e5635`。调试签名跨构建覆盖安装未验证。
- 新增的 Android 设备 JNI 互操作用例未执行；未进行真机 UI、真实在线接口、第三方源脚本或实际播放验证。

### 搜索空白字符与个人收藏分页回归

基线为 e3010a1，固定 MeloX 子模块 1012f743，沿用补丁 70 之后的 overlay。以下问题均先用模拟数据复现，再运行修复后的测试。

- 60226f3：列表标有两首歌、每页仅一首且没有 total 或 hasMore 时，原先第一页后报“歌单尚未完整加载”。现在依据列表数量继续请求，显式末页仍需通过完整度检查。
- 20fda3e：取消发生在末页读取期间，歌单与收藏仍会再次检查账号。现在读取后先检查协程取消状态。两项推送至 [#89](https://github.com/stdinin/MeloSnow/actions/runs/52144813998)。
- 362e299：全角空格、不换行空格和混合空白导致跨平台搜索排序偏差。仅统一排序文本，保留原始标题及平台查询。[#90](https://github.com/stdinin/MeloSnow/actions/runs/52144909344) 包含上述三项。

本机通过 bash build.sh prepare 和 git diff --check。独立 JVM 测试使用 Kotlin 2.1.20、JUnit 4.13.2、生成树模型、overlay 代码及临时 Android / Compose 桩，隔离编译 collectionCatalogId。ImportedPlaylistsTest、ImportedCollectionsTest、LxSearchOrderTest 合计 19 项通过。未验证设备界面、Android 文件写入、真实账号、在线音源或播放。全量测试与 APK 需以对应 Actions 产物为准。

已下载并检查两次 Actions 归档。#89 共 1677 通过、5 跳过；#90（362e299）359 份 XML 共 1678 通过、5 跳过，均无失败或错误。#90 上述三组测试 19 项全部通过。

- [#90 debug-results](https://github.com/stdinin/MeloSnow/actions/runs/52144909344/artifacts/17991586558) 的 SHA-256 与 GitHub 一致，值为 91b367d13b11b692f2e5a68ffb7a17e422a4839aa4571bbf1b2c2269b0b3b61d。
- ZIP 与内层 arm64 debug APK 完整性通过。APK 共 69,166,191 字节，SHA-256 为 c1069e7c77b8a22a22397bd40e20846362908f11e82a0172c8356e737fa710f2。未验证安装或跨版本签名兼容性。

### 咪咕分组搜索分页

b79a8a3 修复缺少 totalCount 时一组返回整页歌曲却无法翻页的问题。使用本地 JSON 对解析器做回归，旧版断言失败，修复后整页可继续、短页停止、明确总数优先。未连接平台。bash build.sh prepare 与 git diff --check 通过。

[Android #91](https://github.com/stdinin/MeloSnow/actions/runs/52148112626) 通过，360 份 JUnit XML 共 1684 项，1679 通过、5 跳过、0 失败、0 错误。[归档](https://github.com/stdinin/MeloSnow/actions/runs/52148112626/artifacts/17992011788) SHA-256 与 GitHub 一致，ZIP 与内层 APK 完整性通过。arm64 debug APK 为 69,166,031 字节，SHA-256 为 4158c4c654d9172682e88823ae7f1c5ab3a87064b08bc91c6b7938ee9f6f4dfb。

后续设备验收：在搜索页用“咪咕：”前缀配合授权测试环境核对翻页与回退，在收藏导入界面核对末页取消后本机副本和续传进度。未验证真机安装、签名覆盖、联网或播放。

### 咪咕搜索异常响应

4fb24de 使用模拟 JSON 复现错误类型的 songResultData 或 resultList 被视为空页的问题。修复后由搜索页现有异常处理提示错误，缺失、null 和正常空列表仍返回空页。本地解析测试先失败再通过，两项均通过，bash build.sh prepare 与 git diff --check 通过。

[Android #92](https://github.com/stdinin/MeloSnow/actions/runs/52149870393) 的 360 份 XML 合计 1680 通过、5 跳过、0 失败、0 错误。[归档](https://github.com/stdinin/MeloSnow/actions/runs/52149870393/artifacts/17993135047) 摘要与 GitHub 一致，ZIP 和 arm64 debug APK 完整性通过。APK 为 69,166,091 字节，SHA-256 为 9180ec1590960490cc214536352d242e75246300d8578524afb9bf86f937a62f。待设备验证异常提示和重试，未联网访问音乐平台。

## 真机/模拟器离线冒烟测试

在有 Android SDK、已连接并授权设备的开发机上执行：

```bash
adb devices
bash tools/device-smoke.sh <设备序列号>
```

构建要求与 Android CI 一致（JDK 17，SDK 37.1 / build-tools 37.0.0 / NDK 29.0.14206865）。脚本显式选择 ABI 和设备，安装前用 aapt 检查两个包名；使用独立 `io.github.stdinin.melosnow.deviceqa` 及其测试包，不卸载或覆盖正常安装。依次验证合成搜索响应、LX QuickJS JNI 回调/二进制缓冲、AtomicFile 收藏快照写入失败回滚、资料库快照幂等合并与收藏设置保留。如果五个测试没有全部通过，返回非零退出码。输出日志位于 `.work/prepare/android/device-smoke.log`。设备测试包可能留在设备上，可手动卸载 QA 专用包。

这些设备用例不请求真实歌曲、不导入真实账号，也不验证界面与线上音源。需要另行在 Xiaomi 13 和 Redmi Pad Pro 上按上面的真机待验收清单测试。当前开发环境未连接 Android 设备，不能将脚本准备完成等同于真机通过。

## 夜间开发合并基线

[合并提交 87fc042](https://github.com/stdinin/MeloSnow/commit/87fc042bcac167de6b124c6748c93b5f0ef4c0a0) 的 [Android CI #99](https://github.com/stdinin/MeloSnow/actions/runs/52219825957) 完成 JVM 测试和 APK 构建。下载归档并验证 SHA-256（34981d2b1c008eba5b2c615a60a1457b1bbccab1bca8cd9c37c631c4e76431ef）及 ZIP 完整性；362 份 JUnit XML 共 1693 项，1688 通过、5 跳过、0 失败、0 错误。这是合并基线，不代表后续固定签名、平板布局和资料库迁移代码已通过 CI 或设备测试。

## 2026-12-28 · 固定签名、Build-Tools 37 修复与连续三版 CI 验证

- 修复根因：CI #107 / #108 / #119 在 `Publish main debug APK with verified signer` 阶段失败，原因为 Android Build-Tools 37.0.0 的 `apksigner verify --print-certs` 输出前缀由 `Signer #1` 变更为 `V2 Signer:` / `V3.0 Signer:`。提交 [d282fdf](https://github.com/stdinin/MeloSnow/commit/d282fdfed90603beb3e343a6d27597d071c9811a)、[53dcdbc](https://github.com/stdinin/MeloSnow/commit/53dcdbcec5f6794df734d6a5a7ee9d19da9eaab3)、[7f73c1b](https://github.com/stdinin/MeloSnow/commit/7f73c1b961447c4ae4dc4e67d334518c333bc629) 修复了解析逻辑，补齐 ZIP 与 `aapt` 包名校验、通用包 `app-universal-debug.apk`、`SHA256SUMS`、`BUILD-INFO.txt`、单调递增 `versionCode` 及完整日志归档。
- 已在仓库配置 GitHub Actions Secrets（`MELOSNOW_SIGNING_KEYSTORE_B64`、`MELOSNOW_SIGNING_PASSWORD`）与 Variable（`MELOSNOW_SIGNER_SHA256`），固定签名证书 SHA-256 为 `349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16`。
- 连续三次主线构建均下载并校验通过（均为 `367` 份 JUnit XML，共 `1718` 项：**1713 通过、5 跳过、0 失败、0 错误**；包名均为 `io.github.stdinin.melosnow.dev`，签名方案 v2+v3，唯一证书 SHA-256 完全一致）：

| 构建 | 提交 | versionCode | arm64-v8a SHA-256 | universal SHA-256 | 证书 SHA-256 |
| --- | --- | ---: | --- | --- | --- |
| [#121](https://github.com/stdinin/MeloSnow/actions/runs/52224871338) | [53dcdbc](https://github.com/stdinin/MeloSnow/commit/53dcdbcec5f6794df734d6a5a7ee9d19da9eaab3) | 153 | `ee5aa3240ef9ed8b5cff2d27c90a097304fff4c8e12d60a25a91f265d811d67f` | `3b565697d6b07d4e60507510021b151a3dc46e1d0c7eec7e4bb0dab0c5a54fd6` | `349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16` |
| [#122](https://github.com/stdinin/MeloSnow/actions/runs/52226219255) | [34ffc1e](https://github.com/stdinin/MeloSnow/commit/34ffc1ee8a0659c48c4da64e47a07de795bd04e7) | 154 | `d6169a52b3e59a82e4c2ffff7769834ee40afc5b89407018116949b56468066a` | `c75d1fe3e0e4270c1abc80a1db555ad77c67c9a4acb8d7f22e0f83ebb17b1e35` | `349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16` |
| [#123](https://github.com/stdinin/MeloSnow/actions/runs/52227154987) | [7f73c1b](https://github.com/stdinin/MeloSnow/commit/7f73c1b961447c4ae4dc4e67d334518c333bc629) | 155 | `0650546a8ddcbf1aa470ac898bf1837bb7a609ea1eaaa4ece29d75dbf9d4f32c` | `a8d5433a0e5cd0903dd03964bd53a63d0f82d32f0c119cebedc46de98fc3b4c8` | `349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16` |

- [#123 debug-results](https://github.com/stdinin/MeloSnow/actions/runs/52227154987/artifacts/18023292370)（154,973,806 字节，归档 SHA-256 `4c15ce6200875eebe0b2897295ccea2fbcbda6db4918a1fafea7c4ce30ada356`）解压后执行 `sha256sum -c SHA256SUMS` 零告警全通过，ZIP 完整性与 `apksigner verify` 均通过。
- **未在云端无设备环境中完成的验证**：本云端 Linux 容器未连接物理 Android 设备且无 `/dev/kvm`，因此无法实际执行 `adb install -r` 跨版本真机覆盖安装及本机收藏/歌单留存验证；同时旧预览版使用的临时构建机签名无法找回，首次迁移需按 `docs/signing.md` 导出备份后卸载重装一次，此后即可在真机上用 #122 与 #123（或后续任意连续两版）直接覆盖安装验证。
