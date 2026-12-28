# MeloSnow 构建、校验与交付说明

## 1. 环境要求

- **JDK**: 17（Temurin / OpenJDK 17）
- **Android SDK**: `platforms;android-37.1`, `build-tools;37.0.0`, `ndk;29.0.14206865`, `cmake;3.22.1`, `platform-tools`
- **Python 3**（用于 `tools/prepare.py` 补丁准备和 ZIP 完整性检查）
- **Pinned Upstream Submodule**: `upstream/melox` @ `1012f74313c4a69e8052acbf46ab73903c2e1bdf`

云端或新建 Ubuntu 开发机可直接运行 `.agents/install.sh` 完成上述依赖的幂等安装。

## 2. 本地常用构建命令

```bash
# 1. 仅准备合并补丁与 overlay 后的工程树（不编译）
bash build.sh prepare

# 2. 运行签名与发布脚本回归测试（含 Build-Tools 37 apksigner 校验）
bash tools/test-signing.sh

# 3. 仅运行全量 JVM 单元测试
bash build.sh test

# 4. 运行全量 JVM 单元测试并构建 debug APK（arm64-v8a / armeabi-v7a / universal）
bash build.sh debug

# 5. 构建固定签名的 release APK（需要本地 ~/.config/melosnow/signing 或环境变量凭据）
bash build.sh release

# 6. 构建原版 MeloX 基线对比包
bash build.sh baseline
```

可选环境变量 / Gradle 属性：

- `MELOSNOW_BUILD_REV=<正整数>`：控制 `versionCode = 32 + MELOSNOW_BUILD_REV`（CI 中自动使用 `GITHUB_RUN_NUMBER`）。
- `-PmeloxUniversalApk=false`：仅构建按 ABI 拆分的 APK，跳过 universal APK。

## 3. GitHub Actions CI 流水线（`.github/workflows/android.yml`）

每次推送代码、提交 PR 或手动触发 `workflow_dispatch` 时自动执行：

1. 检出仓库与固定 `upstream/melox` 子模块。
2. 安装 JDK 17 与 Android SDK (`android-37.1`, `build-tools;37.0.0`, `ndk;29.0.14206865`)。
3. 执行 `bash tools/test-signing.sh` 回归测试签名脚本（覆盖 Build-Tools 37 输出格式、多签名拒绝、损坏包拒绝、包名校验与真实 `apksigner` 签名验证）。
4. 执行 `bash build.sh <mode>`：
   - 运行 `:app:testDebugUnitTest` 全量 JVM 单元测试；
   - 运行 `:app:assembleDebug`（含 `arm64-v8a`、`armeabi-v7a`、`universal`）及 `:app:compileDebugAndroidTestKotlin`；
   - 完整日志实时写入 `.work/<mode>-build.log`，即使失败也会随构建产物归档。
5. 执行 `bash tools/publish-debug-apks.sh`：
   - `main` 分支使用 GitHub Actions Secrets 中的固定 PKCS#12 证书重签（debug）或验签（release）；
   - 对每个 APK 依次执行 ZIP 完整性检查、`apksigner verify --print-certs` 单证书及指纹匹配检查、`aapt dump badging` 包名与版本号检查；
   - 自动生成 `SHA256SUMS`、`BUILD-INFO.txt` 与 `signing-report.txt`。
6. 在 GitHub Actions Job Summary 输出 Commit、版本号、签名指纹和校验和，并归档 `debug-results`（保留 14 天）。

## 4. 下载产物校验与真机覆盖安装验证

下载 GitHub Actions 中的 `debug-results` 压缩包并解压后，进入 `outputs/apk/published/`（或对应解压目录）：

```bash
# 1. 校验 APK 文件完整性
sha256sum -c SHA256SUMS

# 2. 校验签名证书 SHA-256（应全部为 349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16）
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs -v app-arm64-v8a-debug.apk

# 3. 核对包名与单调递增的 versionCode
"$ANDROID_HOME/build-tools/37.0.0/aapt" dump badging app-arm64-v8a-debug.apk | head -n 1

# 4. 连续两版覆盖安装验证（在已授权 ADB 的手机/平板上执行）
#    先安装较旧的固定签名版，创建/导入收藏与歌单，再覆盖安装较新的固定签名版：
adb install -r <版本1>/app-arm64-v8a-debug.apk
# （在应用内确认本地收藏与歌单数据存在）
adb install -r <版本2>/app-arm64-v8a-debug.apk
# （重新打开应用，确认不卸载即可安装成功且本地收藏、歌单及设置完整保留）
```

如需运行隔离包名的设备冒烟测试（不触碰正常安装的 MeloSnow 数据）：

```bash
bash tools/device-smoke.sh <设备序列号>
```
