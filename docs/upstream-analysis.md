# MeloSnow · P0 工程基线

根目录 README 保留产品需求。MeloX 0.8.1 的 Android 工程以 gitlink 固定在 [1012f74313](https://github.com/MeloX-Third/MeloX-Android/tree/1012f74313c4a69e8052acbf46ab73903c2e1bdf)，上游 LICENSE 为 GPLv3。分发时保留许可证、声明及对应源码。没有复制上游发布工作流，没有修改手机视觉组件。运行 bash build.sh prepare 后在 Android Studio 打开 .work/prepare/android。生成目录会被覆盖，修改请保存到 overlay/ 或 patches/。默认包名 io.github.stdinin.melosnow，调试版沿用上游后缀，未设置发布密钥。

## 构建和验证

使用 Git、Bash、Python 3、JDK 17、Android SDK 37.1、Build Tools 37.0.0、NDK 29.0.14206865。首次构建需要联网访问 GitHub、Gradle 和 Maven。克隆后从项目根目录运行以下命令。

```sh
git submodule update --init --depth=1
bash build.sh baseline  # 原版 testDebugUnitTest + assembleDebug
bash build.sh test      # 变更版 testDebugUnitTest
bash build.sh debug     # 变更版测试和 debug APK
```

产物在 .work/{baseline,debug}/android/app/build/outputs/apk/debug/。构建产物和密钥不提交。对比同一环境下的两个任务，勿把上游失败归因于适配层。

## 可复用边界

- MeloX 的 core/music/provider/MusicProvider.kt 和 UnifiedMusicService.kt 提供能力接口与聚合搜索。保留原有页面、Media3 服务、队列和本地资源路径。
- core/provider/lxuser 已提供脚本存储、运行时和协议。playback/LxUserPlaybackResolver.kt 支持 musicUrl、pic、lyric。公开目录数据需单独实现。
- [LX Mobile](https://github.com/lyswhut/lx-music-mobile/tree/c7ea485b7c4009fb708c043b4003269ddbe1b54f/src/utils/musicSdk) 与 [LX Desktop](https://github.com/lyswhut/lx-music-desktop/tree/84b463818107c13933505d937519f3554225f537/src/renderer/utils/musicSdk) 的 LICENSE 均为 Apache-2.0。移动版 wy 包含 musicSearch、songList、leaderboard、lyric 等，桌面版还提供部分平台的 album 和 singer。各平台能力不同，按实际能力接入，保留来源 ID。未内置第三方音源或凭据。
