# MeloSnow 验证记录 · 2026-12-27

验证代码 [1f5cf3c](https://github.com/stdinin/MeloSnow/commit/1f5cf3c0a2783b5cf17644506922976f94a4e369) · [GitHub Actions](https://github.com/stdinin/MeloSnow/actions/runs/52106099516)

- 原版 MeloX 的 [baseline](https://github.com/stdinin/MeloSnow/actions/runs/52103837816/job/161110781457) 完成 testDebugUnitTest、assembleDebug。早期运行有 Java heap space 错误。现已将 GitHub Actions 的堆上限设为 4 GB，分别运行单测和打包。
- 弥雪构建两个步骤均成功。下载 debug-results 后验证 ZIP 及内层 APK 压缩完整性，统计 338 个 JUnit XML 文件。1578 项中通过 1573 项，跳过 5 项，失败和错误均为 0。
- 新增 LxWyCatalogTest 4 项、LxSongSearchTest 2 项、MeloSnowLxPolicyTest 4 项全部通过。修复早期的占位歌词和请求失败回退后，原有 NeteaseLyricsFallbackTest 5 项通过。未移除原有用例。
- 跳过项分别来自 JapaneseG2pGoldenTest、PackagedLoginTest、PluginManagerTest、QQMusicRichLyricsIntegrationTest、BsPatchTest。未据此认定在线请求通过。
- app-arm64-v8a-debug.apk 为调试版，68989303 字节。SHA-256 为 7a800336ab99dd97fbfd05f5f53dfea664597cacb5bab965515a756fa2cef166。构建机调试签名不保证跨运行覆盖安装，未配置固定发布签名。

## 真机待验收

1. 首次安装后验证本地文件、授权关闭和未导入脚本三个场景。开启第三方音源，按授权导入脚本。仅会员兜底与纯 LX 策略互斥。
2. 用自己的测试曲目检查 wy、kw、kg、tx 查询、切页、歌手版本与来源 ID，逐项核对 wy 榜单、分类、专辑、歌手、歌单顺序和歌词。其他平台的非歌曲目录仍有原版入口。
3. 使用合法测试资源验证两种播放 URI、首个脚本失败、音质降级、停用、改序、过期刷新、快速切歌、拖动及后台通知。初始化成功不能替代实际出声验证。
4. 本阶段不覆盖账号导入、全局 UI 和平板布局改造。仅复用原有设置组件增加脚本管理操作。
