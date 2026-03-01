## Why

仓库当前的 README 其实是一份 MVP 商业计划书，内容详尽但不符合 GitHub 访客快速了解、安装与体验产品的预期。缺少 README 级别的安装指引、截图、功能列表会降低开源曝光、贡献意愿与 Star 转化，因此需要重写一个面向用户的 README，同时把原计划书迁移到更合适的文件。

## What Changes

- 将现有 README 重命名/迁移为单独的“计划书”文档（如 `PLAN.md`），保持历史内容完整。
- 在仓库根目录创建新的 README，聚焦用户视角：项目简介、关键特性、安装步骤、配置（BYOK）、截图/预览、贡献指南、许可证链接等。
- 在新 README 中引用前述开源协议章节与插件生态说明，保持信息一致。
- 更新必要的仓库引用（如 Issue/PR 模板、GitHub description）以指向新 README 结构（如需）。

## Capabilities

### New Capabilities
- `user-facing-readme`: 面向终端用户和贡献者的 README 结构，提供快速了解、安装、配置和贡献入口。

### Modified Capabilities
- `none`

## Impact

- README.md 将被重写，现有内容需搬迁到 `PLAN.md` 或类似文件。
- 可能需要新增资源（截图、徽章、表格等）或链接到现有文档。
- GitHub 仓库首页、社区公告、模板等引用 README 的位置都可能受到影响，需要审查。
