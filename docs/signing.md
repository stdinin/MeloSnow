# 固定 MeloSnow APK 签名与发布策略

## 1. 签名架构与策略

主分支 `main` 的 Android 工作流（`.github/workflows/android.yml`）使用同一张固定 PKCS#12 证书对 `debug` 与 `release` 构建进行签名与强校验（Fail-Closed）：

| 构建类型 | applicationId | 签名方式 | 校验策略 |
| --- | --- | --- | --- |
| `main` `debug` | `io.github.stdinin.melosnow.dev` | Gradle 打包后由 `tools/publish-debug-apks.sh` 使用固定 PKCS#12 证书（v2+v3，禁用 v4）重签 | ZIP 完整性 + `apksigner verify` 唯一证书匹配 `MELOSNOW_SIGNER_SHA256` + `aapt dump badging` 包名校验 |
| `main` `release` | `io.github.stdinin.melosnow` | `build.sh release` 在临时目录写入 `0600` 权限 `keystore.properties`（退出即清理），由 Gradle `meloxRelease` 直接签名（v2+v3，禁用 v4） | `MELOSNOW_RESIGN=false` 模式下由 `tools/publish-debug-apks.sh` 校验 ZIP、唯一证书指纹与包名 |
| 非 `main` / `baseline` | `io.github.stdinin.melosnow.dev` / `com.lladlam.melox.android.dev` | 预览签名（不读取固定私钥 secrets） | ZIP + `apksigner` + `aapt` 校验，`signing-report.txt` 明确标记 `mode=preview` |

任一项签名配置缺失、证书指纹不匹配、出现多签名者或 APK 完整性受损时，发布步骤立即失败且**不产出 APK**（测试报告与构建日志仍会归档以便排障）。

## 2. GitHub Actions Secrets 与 Variable

仓库中严禁提交任何密钥文件（`.p12`、`.jks`、`.keystore`、`keystore.properties`、`password`）。所有签名凭据通过 GitHub Actions 管理：

| 类型 | 名称 | 说明 |
| --- | --- | --- |
| Repository Secret | `MELOSNOW_SIGNING_KEYSTORE_B64` | PKCS#12 密钥库（别名 `melosnow`，RSA 3072，10000 天有效期）的 Base64 编码 |
| Repository Secret | `MELOSNOW_SIGNING_PASSWORD` | 密钥库与私钥口令（64 位随机十六进制） |
| Repository Variable | `MELOSNOW_SIGNER_SHA256` | 固定签名证书的 SHA-256 指纹（公开值，用于 Fail-Closed 校验） |

当前仓库 `stdinin/MeloSnow` 已配置的固定签名证书 SHA-256 指纹：

```text
349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16
```

## 3. 版本号与产物对应

- CI 自动将 `MELOSNOW_BUILD_REV=${{ github.run_number }}` 传入 `build.sh`，对应 Gradle `-PmeloxBuildRev`，使 `versionCode = 32 + run_number` 随每次 CI 构建单调递增。
- 应用内 `BuildConfig.GIT_SHA` 自动写入构建时的完整 40 位 Git Commit SHA。
- 每次成功构建自动归档以下文件：
  - `app-arm64-v8a-debug.apk`（主流 64 位 Android 手机/平板）
  - `app-universal-debug.apk`（全架构通用包）
  - `SHA256SUMS`（可直接执行 `sha256sum -c SHA256SUMS` 校验）
  - `BUILD-INFO.txt`（Commit SHA、Run Number、包名、versionCode、大小、APK SHA-256 与签名指纹）
  - `signing-report.txt`（签名模式 `persistent`/`preview` 及各 APK 签名指纹）
  - JUnit HTML/XML 测试报告与完整构建日志 `debug-build.log`

## 4. 旧预览版迁移与覆盖安装说明

**重要说明（关于历史预览版签名）：**

- 此前未配置固定签名时（如 CI #37、#66、#80、#90、#91、#92、#99 等历史构建），每个 GitHub Actions 临时构建机都会各自随机生成一次性 `~/.android/debug.keystore`，构建机销毁后私钥即永久丢失，**无法找回旧签名**。
- 因此，设备上此前安装的旧预览版 APK **不能**直接被新的固定签名包覆盖安装（Android 会因签名不同拒绝升级并报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。
- **一次性迁移步骤（避免丢失本机收藏与歌单）：**
  1. 在旧版 MeloSnow 中打开资料库导出功能，导出统一收藏与歌单快照，并确认导出文件非空可读。
  2. 卸载旧预览版，安装带有固定签名（`349dc380f25f8ef96bb6c98e98f31af2c3aa24d3390966a70f3540c488931c16`）的新版 APK。
  3. 在新版中导入刚才备份的快照，核对收藏、歌单与设置完整恢复。
- 完成这一次迁移后，**后续所有 `main` 固定签名版本均保持相同的 `applicationId`、相同的签名证书和单调递增的 `versionCode`，可直接覆盖安装且保留本机数据**。

## 5. 本地离线密钥初始化 / 托管备份说明

如需在个人可信 Linux/WSL 机器上初始化或备份密钥，可使用仓库脚本：

```bash
bash tools/setup-signing.sh stdinin/MeloSnow
```

脚本会在 `~/.config/melosnow/signing/`（权限 `700`/`600`）生成或复用密钥与密码并同步到 GitHub Actions Secrets。若仓库已固定其他证书指纹，脚本会拒绝覆盖以防止误换签导致用户无法升级。

> 注意：GitHub Actions Secrets 为只写存储，无法从 GitHub 网页下载导出私钥。如需在个人物理设备上长期离线备份私钥，请在首次正式迁移安装前于个人可信机器上自行生成密钥并重新配置三项 GitHub Actions 参数（配置前需先在仓库 Variables 中清除旧 `MELOSNOW_SIGNER_SHA256`）。
