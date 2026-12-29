---
name: verify
description: 在 NotiClaw 合并前、APK 发包前或用户要求端到端验收时使用。实跑单测、Lint、签名、通知监听到英文改写与 TTS、支持包导出，逐项贴出脱敏结果。
---

# NotiClaw 端到端验收

在仓库根目录对候选提交执行。先记录 `git rev-parse HEAD`、`git status --short`、合并或发包、构建变体及设备 API/ABI。候选代码或 APK 变化后重新验收。

**Agent 必须跑完并在回复或已获授权的 PR 描述中贴出下表结果。** 失败后继续完成独立项，缺环境、缺产物、候选版本缺功能均写「阻塞」和原因。真机待确认写「需用户验」。有失败、阻塞、待验或缺证据时，结论为「未完成」，不得放行合并或发包。验收本身不授权发布、打标签或合并。

只用隔离测试设备和虚构通知，关闭外部转发和云端改写。日志、支持包在本地检查，禁止上传原包、原始通知、设备标识、密钥或未脱敏日志。

## 1. 单测与 Lint

```sh
./gradlew testDebugUnitTest lintDebug
./gradlew :app:assembleDebug
```

检查退出码和 `app/build/test-results/testDebugUnitTest/`、`app/build/reports/lint-results-debug.html`，统计测试总数、失败、跳过和 Lint 错误、警告。无测试或关键用例跳过须查明。核对 `DecisionMergerTest.nonCompleteObservationsCanNeverAutoDismiss` 等用例通过，确保缺失、隐藏、纯媒体和截断内容不会被自动清除。

## 2. 验证实际 APK

合并验收用本轮 Debug APK。发包验收须逐个验证最终签名的 Release APK（包括分 ABI 发出的每一份），并用匹配 ABI 的候选包做后续冒烟。按 `app/build.gradle.kts`，缺少签名配置时 Release 可能未签名。有配置时可用 `./gradlew :app:assembleRelease -Pnoticlaw.abiSplits=true`，或取同一提交的已签名构件。切勿用 Debug 结果替代 Release。

```sh
# 按本机 SDK 和本次产物修改
signer="$ANDROID_HOME/build-tools/36.0.0/apksigner"
apk=app/build/outputs/apk/debug/app-debug.apk
shasum -a 256 "$apk"
"$signer" verify --verbose --print-certs "$apk"
```

要求退出码为 0，记录 V1/V2/V3 实际布尔值和证书 SHA-256。当前 minSdk 24，检查 V2 为 true。发包还须与可信的上版正式证书或已核准的签名基准比对。缺基准、证书不符、漏包或验签失败均不得发包。

## 3. 模拟通知 → 监听 → 改写 → TTS

从 `adb devices` 选择隔离设备并设置 `ANDROID_SERIAL`。安装启动，完成或跳过首次引导，确认首页可用、无崩溃。通过系统设置授予通知使用权，或仅在临时模拟器上执行最后一行。

```sh
adb install -r "$apk"
adb shell am start -W -n dev.ian.noticlaw/.MainActivity
adb shell cmd notification allow_listener dev.ian.noticlaw/.service.NotiGatewayService
```

1. 确认 `event=listener_connected`。确认播报插件已启用，开启「耳机英文播报」和学习播报，范围选「全部应用」以覆盖 `com.android.shell`，关闭「仅播报重要」限制。准备好本地改写模型和离线英文语音，连接有线或已信任蓝牙耳机，息屏、无通话或媒体占用。无耳机仍须验证监听和安全拦截。
2. 发一条全新、完整的中文测试消息。复测时也换正文，避开去重和翻译缓存。

```sh
adb shell cmd notification post -t Verify "verify-$(date +%s)" "明天下午的读书会改到图书馆东厅"
adb logcat -d --pid="$(adb shell pidof -s dev.ian.noticlaw)" | grep -E 'event=(listener_connected|notification_skipped|ear_stage)'
```

3. 在本次时间窗内按同一通知 key 串起 `EarPipelineTrace`。Debug 看 logcat，Release 查下一步 ZIP 的 `diagnostics/`。要求 `arrival`、`filter`、`queue`、`translate`、`playback` 均有 `outcome=pass`，确认 `translate` 为 `reason=l1_local_model`，`playback` 为 `reason=spoken`，记录引擎与耗时。透传、缓存、模板或降级不能证明模型改写成功。仅收到通知、入队、试听成功或单测通过均不足以证明整条链路。
4. 断开耳机再发不同消息，确认被拦截且无外放。遇到 `skip`、`fallback`、`fail` 记录阶段和原因。若候选分支尚无播报功能，仍注入通知验证监听回调（如 `notification_skipped reason=unmonitored`），改写和 TTS 分别记阻塞。
5. **需用户验（真机）** 在同一候选包上按上述流程锁屏实听，确认英文保留时间、地点和变更含义，仅从信任耳机播出。播报中拔掉耳机或断开蓝牙应停止且不切外放。记录系统版本、耳机类型和用户反馈，模拟器及日志均不能代签。

## 4. 支持包导出

从首页「最近动态」点「全部」进入全部记录页（标题「处理记录」），点顶部「导出」。英文对应 Recent activity → View all → Activity → Export。走系统文件选择器保存到本地，确认成功提示及非空 ZIP，排除误点语料库或消息样本导出。

对导出的本地文件运行 `unzip -t "$zip"` 和 `unzip -Z1 "$zip"`。核对 `manifest.json`、`raw_notifications.csv`、`normalized_notifications.jsonl`、`audit_log.csv`，有诊断日志时检查 `diagnostics/`。仅报告入口、完整性和条目核对结果，清理临时包并恢复测试设置。

## 5. 贴出本轮结果

附提交、变体、设备环境及每项实际命令或操作，填入「通过 / 失败 / 阻塞 / 需用户验」和可核查的脱敏证据。最后给出总判定及未通过项的复测条件。

| 项目 | 状态 | 实测证据 |
| --- | --- | --- |
| 单测、Lint、构建 | | 退出码、计数、报告路径 |
| APK 签名（每包一行） | | ABI、文件与证书 SHA-256、各方案、基准比对 |
| 安装启动、监听 | | 启动结果、连接与模拟通知回调 |
| 英文改写 | | 阶段结果、来源 |
| TTS、安全拦截 | | 播放结果、断开耳机后的行为 |
| 真机实听 | | 用户反馈或待验步骤 |
| 支持包 | | 实际路径、ZIP 校验、条目 |
