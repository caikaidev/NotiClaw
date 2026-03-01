# user-facing-readme Specification

## Purpose
TBD - created by archiving change rewrite-user-facing-readme. Update Purpose after archive.
## Requirements
### Requirement: README prioritizes user-facing overview and quick start
README SHALL以面向使用者的语气编写，顶部 1 屏包含项目一句话简介、关键价值、徽章/链接以及指向 `PLAN.md` 的深入计划书链接。

#### Scenario: Visitor lands on repository
- **WHEN** 新访客打开 GitHub 仓库主页
- **THEN** 在 README 首屏读取 NotiClaw 是什么、解决什么痛点，并且能通过明显链接跳转到完整的 PLAN 文档

### Requirement: README provides installation and BYOK setup instructions
README SHALL包含“快速开始/安装”小节，列出获取 APK、构建步骤 (`./gradlew assembleDebug`)、必要权限、BYOK API Key 配置及常见故障；文本 MUST 指向 config 文件或 UI 中配置入口。

#### Scenario: User wants to self-host
- **WHEN** 用户尝试本地编译或安装应用
- **THEN** README 提供可执行的命令、配置项说明与 BYOK/隐私提示，使其无需阅读计划书即可运行 MVP

### Requirement: README showcases features, plugins, and visuals
README SHALL提供“核心特性/插件示例”部分，列举至少两个官方插件（X、Reddit）以及对应行为，并附截图、动图或 TODO 占位符说明；若暂缺图片需注明“即将补充”。

#### Scenario: Potential contributor evaluates scope
- **WHEN** 潜在贡献者浏览 README 的特性段落
- **THEN** 能看到插件示例、操作流程或视觉参考，从而判断如何参与

### Requirement: README links licensing, contribution, and community info
README SHALL在文末包含贡献指南链接（CONTRIBUTING 或 Issue 模板指引）、开源协议章节（引用现有 GPLv3 说明与 LICENSE）、以及社区/联系渠道（例如 Telegram/Issues）；这些链接 MUST 有效且与当前仓库结构一致。

#### Scenario: Contributor opens community section
- **WHEN** 贡献者在 README 中寻找如何提 Issue/PR
- **THEN** 能找到明确的贡献指南与许可证说明，无需再阅读 PLAN 才能了解流程

