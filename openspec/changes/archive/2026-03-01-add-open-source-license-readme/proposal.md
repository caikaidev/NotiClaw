## Why

NotiClaw已经在 README 中提到了 GPLv3 与插件豁免理念，但缺少结构化、可复用的“开源协议”章节模板来指引贡献者、插件开发者与潜在商业合作方。为了在首次对外公开时就减少法律疑虑并统一话术，需要在 README 的第一部分补齐开源协议内容，明确核心条款与豁免边界。

## What Changes

- 在 README 的首屏添加独立的“开源协议”章节，统一阐述 GPLv3 适用范围、贡献者义务与隐私承诺。
- 明确 JSON/JS 插件的传染性豁免条款与提交指引，保证第三方插件作者依旧可闭源商业化。
- 补充双重授权（Dual Licensing）与未来商业化路线的对外说明，避免常见 FAQ。
- 附带链接至标准 GPLv3 LICENSE 文件（如仓库尚未提供则一并补齐）。

## Capabilities

### New Capabilities
- `readme-open-source-license`: README 中提供系统化的开源协议声明，覆盖 GPLv3 传染范围、插件豁免、贡献规范与商业授权提示。

### Modified Capabilities


## Impact

- README.md 的前置章节需要重写或插入新的“开源协议”内容。
- 如果仓库缺少标准 LICENSE 文件，则需在根目录新增 `LICENSE` 并引用。
- 相关对外传播材料、Issue 模板可能引用新的协议文本（未来可拓展）。
