# 固定 MeloSnow 调试包签名

主分支 Android 工作流在测试及打包成功后发布 APK。若配置以下三项，使用固定 PKCS#12 密钥重新签名每个 ABI 的 APK，并用 Android SDK `apksigner verify --print-certs` 校验唯一签名证书的 SHA-256。任一项缺失或证书不匹配时，不发布 APK（测试报告仍保留）。三项全部未配置时继续发布临时签名预览版，报告明确标记 `mode=preview`。非 main 构建不使用固定签名。包名、版本和既有 Gradle 构建逻辑不变。

| 类型 | 名称 |
| --- | --- |
| GitHub Actions repository secret | MELOSNOW_SIGNING_KEYSTORE_B64 |
| GitHub Actions repository secret | MELOSNOW_SIGNING_PASSWORD |
| GitHub Actions repository variable | MELOSNOW_SIGNER_SHA256 |

## 一次性配置

在自己的可信 Linux/WSL 环境中安装 JDK（keytool）、OpenSSL、GitHub CLI，以仓库管理员账号完成 `gh auth login`。克隆本仓库后执行：

```bash
bash tools/setup-signing.sh stdinin/MeloSnow
```

脚本在 `~/.config/melosnow/signing/` 中生成一次密钥及随机密码（仅当前用户可读），将密钥和密码发送到 GitHub Actions secrets，写入公开证书指纹 variable。请将密钥文件和密码妥善备份，勿提交到仓库。后续执行会复用原密钥；若仓库已固定其他证书，拒绝覆盖指纹。已有固定密钥的用户可以先恢复上述两个文件（PKCS#12，别名 melosnow；密钥密码与存储密码相同）再运行此脚本。

从仓库 Actions 手动触发 Android 工作流，检查 debug-results 中的 signing-report.txt 为 persistent，且每个签名指纹与本机记录一致。以后相同包名、固定签名且版本号不倒退即可覆盖安装。旧版使用不同签名的 APK 无法被新密钥覆盖；先导出/备份本机数据，确认备份可恢复后再迁移。不要为测试自动卸载旧版。

本项目不包含签名私钥。没有仓库 secrets 写入权限的开发环境只能完成构建配置，不能宣称固定签名已经启用。
