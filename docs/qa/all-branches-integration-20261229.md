# 2026-12-29 分支整合

基线 `f2185c7`（已包含 PR #13）；按远端分支当时的 HEAD 整合，不删除分支。

| 分支 | HEAD | 处理 |
|---|---|---|
| qa/library-import-durability | 27b1159 | PR #14，收藏导入边界、恢复和删除校验；Android CI #243 通过 |
| qa/build-239-device-verification | 84cf253 | 合并隔离 QA 工作流与平板导航/播放旋转测试 |
| qa/full-online-emulator-test | 7c0affd | 合并全量模拟器验收工作流 |
| feat/lx-auto-source-recovery | 4c05528 | 已由 PR #13 的重整代码替代，纳入 Git 祖先关系但保留新版实现 |
| qa/lx-auto-source-recovery-emulator | e0cf428 | 保留独立模拟器验收工作流；不重新引入旧补丁 |

新增的三个模拟器 QA 工作流保留原分支触发规则，并开放手动运行；不作为 main 每次 push 的自动阻断项或发布依据。此前 Build 239 验收记录：15 项基础设备测试及 4 项平板播放测试成功，但平板完整导航/旋转测试未完成；另一分支 19 项 instrumentation 通过，但平板启动之后 ADB 连接关闭，整条流程失败。旧版恢复分支 CI 失败，不能作为当前代码通过依据。保留上述失败记录，不把测试代码合并等同于验收通过。当前固定签名 Android 主构建工作流保持原行为。

实际合并集的 CI 与设备验收以新 main 的运行记录为准。
