# readme-open-source-license Specification

## Purpose
TBD - created by archiving change add-open-source-license-readme. Update Purpose after archive.
## Requirements
### Requirement: README exposes GPLv3 license summary near the top
README SHALL包含一个命名为“开源协议声明”或等效措辞的二级章节，该章节位于“项目概述”后 1 屏内，用中文概述项目采用 GPLv3，并解释协议的传染范围、BYOK 隐私假设与英文原文指向。

#### Scenario: Reader opens README
- **WHEN** 新访客打开仓库首页 README
- **THEN** 在首屏即可看到明确说明“本项目在 GPLv3 下发布，并附带英文原文链接”的段落

### Requirement: README documents plugin exemption policy
README SHALL 在开源协议章节中包含“插件豁免”小节，说明通过 JSON/JS 接口开发的第三方插件被视为独立作品，可闭源或商业化，但须遵守公开 API 约定；文本还需声明该说明不构成法律建议。

#### Scenario: Plugin author reviews policy
- **WHEN** 插件开发者查阅 README 的开源协议章节
- **THEN** 能读到插件可闭源商业化且不受 GPLv3 传染的明确声明，并看到“非法律建议”的提示

### Requirement: README links to LICENSE file and notes dual-licensing path
README SHALL 链接根目录的 `LICENSE`（GPLv3 原文），并在同一章节列出“Dual Licensing / 商业授权计划”说明，描述未来可提供商业授权，但当前仍以 GPLv3 开源；文本须提示企业如需商业条款可另行联系。

#### Scenario: Enterprise team evaluates adoption
- **WHEN** 企业用户阅读 README 以评估合规性
- **THEN** 能点击到 `LICENSE` 原文，并看到针对商业授权的说明和联系途径，理解当前默认 GPLv3 许可

