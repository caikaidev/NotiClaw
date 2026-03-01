## Context

README.md 目前仅在“开源协议与商业化策略”章节中以 bullet 形式描述 GPLv3、插件豁免与 Dual Licensing 设想，缺乏标准化的协议章节结构与对 LICENSE 文件的引用。仓库根目录也没有正式的 GPLv3 LICENSE 文件，导致项目对外开源声明不完整。我们需要在 README 的开篇区域建立一个权威的“开源协议”段落，并同步提供标准 GPLv3 正文，以支撑后续商业传播和贡献者的法律安全感。

## Goals / Non-Goals

**Goals:**
- 让 README 在前 1-2 屏即向读者清晰呈现许可证类型、传染范围与插件豁免。
- 引入官方 GPLv3 LICENSE 文件并在 README 中引用，确保法律文本权威。
- 给插件开发者和潜在商业伙伴提供可以直接引用的条款，包括 BYOK、隐私、Dual Licensing 预期。

**Non-Goals:**
- 不处理 README 其他章节（架构、路线图等）的内容重写。
- 不在此阶段落实 Dual Licensing 商业合同或付费条款，仅提供说明。
- 不更改应用代码中的版权头或自动化验证流程。

## Decisions

1. **GPLv3 正文落地方式**：将 [GNU GPLv3 官方英文文本](https://www.gnu.org/licenses/gpl-3.0.txt) 复制到根目录 `LICENSE`，保留原文，避免翻译歧义。README 中提供中文版概述与英文原文链接。
2. **README 章节调整**：在现有“项目概述”之后新增“开源协议声明”章节，结构包含：许可证简介、传染性说明、插件豁免、贡献者要求、Dual Licensing 展望。使用简明 bullet + 粗体关键词，语言为中文，必要时附英文关键字。
3. **插件豁免描述**：明确 JSON/JS 插件与主仓库之间的接口边界，声明插件可保持闭源并自由定价，同时鼓励提交示例到 `plugins-community`。该段落放在新章节内，并通过锚点引用 README 其他位置的插件生态计划。
4. **贡献与合规提示**：在新章节内添加“贡献须知”小节，概括 CLA/署名要求（若无 CLA 就说明采用 GitHub 默认 DCO），以及 BYOK 隐私承诺，让贡献者明白数据不会上传开发者服务器。
5. **链接策略**：README 中所有提到许可证细节的地方都跳转到同一章节或 LICENSE 文件，避免信息分散。未来 Issue/PR 模板可沿用此链接（本次仅在 README 中配好 anchor）。

## Risks / Trade-offs

- **法律措辞理解偏差** → 采用官方 GPLv3 英文原文并在 README 中说明“以英文为准”；中文解释仅供理解。
- **插件豁免被误解为法律意见** → 在 README 声明“非法律建议”，鼓励企业自行咨询律师，同时强调豁免针对“通过 JSON/JS API 与 Agent 交互的插件”而非派生作品。
- **Dual Licensing 承诺过早** → 以“规划”语气描述商业授权路径，并注明“尚未开放”。避免被视为现成产品。
- **README 首屏信息拥挤** → 使用折叠式小节标题（Markdown 二级/三级）和简洁 bullet，保持可读性。

## Migration Plan

1. 在根目录新增或更新 `LICENSE` 为标准 GPLv3 文本，确保源码引用版权年份与 NotiClaw 项目名称。
2. 更新 README：将新“开源协议声明”小节插入项目概述之后，同时将旧的“开源协议与商业化策略”段落重写为指向新小节的精简描述。
3. 自检：在本地渲染 README，验证锚点/链接正常，确认无英文/中文字符编码问题。
4. 由维护者审核法律措辞，一旦确认后打标签通知社区。

## Open Questions

- 是否需要在未来引入 Contributor License Agreement (CLA) 或者沿用 GitHub 的 DCO 流程？
- README 中的中文版解释是否需要律师专业审阅或翻译成英文版本？
