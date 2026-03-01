# NotiClaw 开发任务列表 (MVP)

基于 `PLAN.md` 和 `README.md` 中的产品路线图和架构设计，将 MVP 阶段的开发工作拆分为以下四个核心模块：

## 1. 基础架构搭建
- [x] **项目初始化**
  - 使用 Kotlin 搭建基本的 Android 原生项目结构。
  - 配置必要基础依赖：Coroutines（异步处理）、Retrofit/OkHttp（网络请求）、Room/DataStore（本地化存储与日志）、Moshi/Gson（JSON 解析）。
- [x] **权限与清单配置**
  - 在 `AndroidManifest.xml` 中声明 `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` 及 `INTERNET` 权限。
- [x] **UI 骨架与配置页界面**
  - 开发 MainActivity 首页，提供插件开关管理及审计日志的数据面板入口。
  - 开发 **Settings (设置页面)**：实现 BYOK (Bring Your Own Key) 表单配置（LLM Provider API Key, Base URL, 默认 Model）。
  - 实现一个简单的自测 (Self-Test) 按钮，通过发测试请求验证 API Key 可用性。
- [x] **本地存储层设计**
  - 配置基于 Room (或简单 SQLite) 的本地数据库，用于存储 **审计日志 (Audit Log)** (记录每条通知原文、请求体、LLM 响应及执行的具体动作)。
  - 实现设置项及 Plugin 本地状态的持久化存储。

## 2. 通知栏监听处理 (感知层)
- [ ] **Notification Gateway 实现**
  - 继承实现系统的 `NotificationListenerService`，命名为 `NotiGatewayService`。
  - 在应用层实现状态检查，引导用户前往系统设置开启“通知使用权 (Notification Access)”。
- [ ] **通知数据实时捕获与解析**
  - 重写 `onNotificationPosted`，拦截流经系统的实时通知。
  - 从 `StatusBarNotification` 中精准提取：`Package Name` (包名)、`Title` (标题)、`Text` (展示文本)、`EXTRA_BIG_TEXT` (长文本内容，处理截断问题)。
- [ ] **Action Engine 动作底层接口**
  - 实现 `cancelNotification(sbn.key)`：实现根据由系统提供的 key 静音秒删废话通知。
  - 实现 `reNotify`：利用自定义高优先级 Channel 原生重发高亮通知（穿透勿扰模式，修改标题/图标或加急震动）。

## 3. LLM Router 实现 (大脑层)
- [ ] **Plugin (插件) 规范定义与加载**
  - 设立 JSON 插件标准 Schema，需包含：`trigger` (触发包名匹配规则), `prompt` (模板化系统提示词), `schema` (期望的格式化输出体), `actions` (由判断结果映射到具体动作)。
  - 实现本地 JSON 文件读取与解析，转为内存在驻对象。
- [ ] **大模型网络调用层封装**
  - 基于 Settings 中用户配置的 API Key / Base URL 初始化网络客户端 (OpenAI-Compatible)。
  - 将提取到的通知文本注入到对应 Plugin 的 `prompt` 模板中。
  - 设置大模型请求参数以确保结构化返回 (使用 JSON Mode 或 Function Calling 约束结果匹配 `schema`)。
- [ ] **路由匹配判定逻辑**
  - 解析通知时，根据 `Package Name` 校验是否击中已启用的任意 Plugin。
  - 调用预设置的大模型进行语义级判定，拦截异常状态（如网络超时）并做平滑降级（如不处理原通知）。

## 4. 整合完整流程 (执行链路与联调)
- [ ] **决策与动作整合分发**
  - 解析 LLM 返回的具体 JSON Verdict（比如 `Signal` 还是 `Noise`）。
  - 通过匹配当前触发的 Plugin 的 `actions` 动作映射字典，下发执行命令到 Action Engine 层完成拦截/放行/重发操作。
- [ ] **透明审计日志写回机制**
  - 核心链路闭环后，立即将本次事件全量信息同步写入 Audit Log 数据库（0 Byte 数据上传验证），并在前端首页呈现最新的处理流水。
- [ ] **官方演示插件集成**
  - 编写并内置 **X (Twitter)** 插件：“Alpha 干货猎手” 规则。
  - 编写并内置 **Reddit** 插件：“兴趣话题哨兵” 规则。
- [ ] **全链路测试 (End-to-End Test)**
  - 使用 ADB 或编写专门的 Mock 工具发送构造好的 X/Reddit 假通知。
  - 验证：`接收监听触发 -> 获取本地插件规则 -> 发送 BYOK 请求 -> 解析大模型返回值 -> Notification 视图变化(消失或重构)` 的真个流程是否畅通无阻。
