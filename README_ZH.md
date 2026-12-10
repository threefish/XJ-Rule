# 星极-规则引擎 XJ-Rule

🔥 **高性能、高并发、可视化的企业级规则引擎 + AI Agent 双核心平台** 🔥

双核驱动：**规则引擎**负责可视化业务规则设计与高并发执行，**AI Agent** 通过自然语言实现智能自动化。基于 Java 21、Akka Actor 模型和 Aviator 表达式引擎构建——规则引擎覆盖 41 种节点类型（流程控制、数据处理、决策逻辑、消息队列、AI 生成）；AI 智能体内核采用阿里巴巴开源的 **AgentScope Java（2.0.4）**，通过 ReAct 循环调度 60+ 内置工具，支持计划模式、子智能体、上下文压缩与三档权限。

[![GitHub stars](https://img.shields.io/github/stars/threefish/rule-engine.svg?style=social&label=Star)](https://github.com/threefish/rule-engine)
[![GitHub forks](https://img.shields.io/github/forks/threefish/rule-engine.svg?style=social&label=Fork)](https://github.com/threefish/rule-engine)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

简体中文 | [English](README.md)

**[前端源码获取](https://github.com/threefish/rule-engine-web)**

## 截图预览

| | |
|:---:|:---:|
| ![AI Agent 对话](screenshot/ai-agent-chat.png) | ![规则流设计器](screenshot/ruleflow-designer.png) |
| *AI Agent — 工具调用、流式输出、上下文计量* | *可视化规则流设计器（ReactFlow + Monaco）* |
| ![工作台](screenshot/automation.png) | ![LLM 用量](screenshot/llm-usage.png) |
| *工作台 — 执行统计一览* | *LLM 用量分析 — Token 成本追踪* |

---

## ✨ 核心特性

### 规则引擎

- **🚀 高性能调度** — Akka Actor 模型实现高并发、异步、容错的规则流程调度；全局 Worker 路由池按需伸缩（初始 200，最大 2000）
- **🎨 可视化设计** — 直观的规则定义和流程编排界面；ReactFlow 画布 + Monaco 编辑器 + 可视化条件构造器
- **⚡ 灵活表达式引擎** — 基于 Aviator，支持复杂条件组合、多种操作符、Decimal 高精度计算、丰富的自定义函数扩展
- **🔄 高可靠执行** — 完整的错误处理策略、自动重试机制、线程安全的 FlowContext 上下文管理、支持同步/异步执行模式
- **📦 41 种节点类型** — 覆盖流程控制、数据处理、规则决策、消息队列、文件操作、AI 能力等场景
- **🔌 多种触发方式** — 手动触发、定时触发（Quartz）、消息队列触发（RabbitMQ/Kafka/MQTT）、动态 URL 与 OpenAPI
- **📊 完善监控体系** — 执行日志、追踪日志、调试模式、性能监控、异常监控、审计日志，全方位可观测

### AI Agent（基于 AgentScope Java）

- **🤖 AgentScope 内核** — 智能体由阿里巴巴开源框架 AgentScope Java（`agentscope-core` / `harness` / `extensions`）的 `HarnessAgent` 驱动，逐请求构建、用完即关
- **🔄 ReAct 循环** — 思考 → 行动 → 观察，自动工具调度与结果整合，支持流式事件
- **🧰 60+ 内置工具** — 规则流、数据库、文件与 PDF、网页、视觉/OCR、知识库、记忆、站点、消息、子智能体与任务——全部通过自然语言调用
- **📋 计划模式与待办** — 先输出结构化计划、经用户确认后再执行；多步任务自动维护待办清单
- **✅ 三档权限** — `FULL`（完全访问）、`AUTO`（自动审批，仅 DDL 强制人工）、`SELECTIVE`（指定工具审批）
- **🧑🤝🧑 子智能体** — 内置 6 个专业子代理（探索、数据分析、报告撰写、资料调研、规则流排查、文档解析），支持 `agent_spawn` 委派
- **🧠 记忆与知识** — 跨会话长期记忆 + RAG 知识库（文档级引用、时效提示）
- **🔌 MCP 与插件** — 平台能力以 MCP Server 对外暴露；支持自定义 Java 插件（ZIP 上传，无需重启）
- **💬 IM 通道** — 企业微信智能机器人与钉钉通道，消息可路由到智能助手或规则流

---

## 🧩 系统架构与模块

后端为多模块 Maven 工程，按「引擎 → 业务 → 智能体 → 启动」分层：

| 模块 | 职责 |
|------|------|
| **engine** | 规则引擎内核：节点定义与校验、Aviator 表达式、Akka Actor 运行时、FlowContext、执行追踪 |
| **service-rule** | 规则业务与管理面：规则流/触发器/日志、认证授权、MCP Server、插件、站点、知识库、消息通道与路由、IM 通道 |
| **service-agent** | AI Agent（AgentX）：AgentScope 内核装配、工具目录、技能、记忆、子智能体、上下文压缩、会话与事件流 |
| **service-runner** | 启动模块（可执行 fat jar）：Spring Boot 主类、配置、内嵌前端静态资源、集成测试 |

```
                        ┌───────────────────────── service-runner ─────────────────────────┐
                        │  Spring Boot 启动 · 配置三层 · 静态资源 · 定时任务                 │
                        └───────────────┬───────────────────────────┬──────────────────────┘
                                        │                           │
                     ┌──────────────────▼──────────┐   ┌────────────▼─────────────────────┐
                     │        service-rule         │   │          service-agent           │
                     │  规则流 · 触发器 · 日志       │   │  AgentScope HarnessAgent 装配     │
                     │  认证授权 · MCP Server       │   │  工具目录 · 技能 · 记忆 · 子智能体  │
                     │  插件 · 站点 · 消息通道/路由   │   │  上下文压缩 · 会话 · SSE 事件流    │
                     └──────────────┬──────────────┘   └────────────┬─────────────────────┘
                                    │                              │
                                    └──────────────┬───────────────┘
                                                   │
                                     ┌─────────────▼─────────────┐
                                     │          engine           │
                                     │  Akka Actor 调度 · 节点行为 │
                                     │  Aviator · FlowContext     │
                                     └───────────────────────────┘
```

---

## 📦 节点类型（41 种）

系统提供 **41 种节点类型**，覆盖常见业务场景：

### 流程控制节点

| 节点类型 | 功能描述 | 特性 |
|----------|----------|------|
| StartNode | 规则流入口点 | 支持多种触发模式（手动、定时、消息队列） |
| EndNode | 规则流终止点 | 标记流程分支结束 |
| SequenceConnNode | 顺序连接节点 | 支持边上的条件判断 |
| ExclusiveGatewayNode | 排他网关 | 按优先级选择唯一分支执行 |
| ParallelGatewayNode | 并行网关 | 同时触发所有后续分支 |
| InclusiveGatewayNode | 包容网关 | 支持多分支汇聚 |
| LoopNode | 循环节点 | 遍历集合执行子流程 |
| DelayWaitNode | 延时等待节点 | 支持延时执行 |

### 数据处理节点

| 节点类型 | 功能描述 | 技术实现 |
|----------|----------|----------|
| AssignmentNode | 变量赋值操作 | Aviator 表达式 |
| DBNode | 数据库操作 | Nutz DAO 框架 |
| RedisNode | Redis 缓存操作 | Jedis 客户端，覆盖 STRING/HASH/LIST/SET/ZSET 等常用操作 |
| CSVNode | CSV 文件读写 | Hutool 工具 |
| ExcelReadNode | Excel 读取 | Apache POI |
| ExcelWriteNode | Excel 写入 | Apache POI |
| WordNode | Word 文档生成 | Apache POI (XWPF) |
| PdfNode | PDF 文档生成 | PDF 库 |

### 规则决策节点

| 节点类型 | 功能描述 | 特性 |
|----------|----------|------|
| RuleSetNode | 规则集判断 | 支持循环、条件分支、动作执行 |
| ScoringCardNode | 评分卡计算 | 支持权重计算、分数汇总 |
| DecisionTablesNode | 决策表匹配 | 表格化规则匹配 |
| DmnDecisionTableNode | DMN 决策表 | 支持 DMN 规范 |

### 接口与网络节点

| 节点类型 | 功能描述 | 特性 |
|----------|----------|------|
| HttpNode | HTTP 请求 | 支持多种超时配置、响应条件判断 |
| FunctionNode | 自定义表达式 | Aviator 脚本执行 |
| ShellNode | Shell 命令执行 | 本地 Shell 命令 |
| SshNode | SSH 远程命令执行 | JSch 库 |
| DownloadFileNode | HTTP 文件下载 | 从 URL 下载文件 |
| FTPNode | FTP 文件传输 | Apache Commons Net |
| EmailNode | 邮件发送 | 支持 HTML/纯文本、附件、SSL |

### 消息队列与通知节点

| 节点类型 | 功能描述 | 特性 |
|----------|----------|------|
| RabbitMQNode | RabbitMQ 消息发送 | 支持多种交换机类型 |
| KafkaNode | Kafka 消息发送 | 支持分区、消息确认模式 |
| MQTTNode | MQTT 消息发布 | 支持 QoS 配置 |
| RocketMQNode | RocketMQ 消息发送 | 阿里巴巴消息队列 |
| DingTalkNode | 钉钉通知 | Webhook 机器人消息 |
| FeishuNode | 飞书通知 | Webhook 机器人消息 |

### AI 节点

| 节点类型 | 功能描述 | 支持平台 |
|----------|----------|----------|
| AITextNode | AI 文本生成 | Deepseek、火山引擎 |
| AIImageNode | AI 图像生成 | Gemini、火山引擎 |
| AITTSNode | AI 语音合成 | Gemini |
| OcrNode | OCR 图像识别 | 多平台支持 |

### 工具节点

| 节点类型 | 功能描述 | 特性 |
|----------|----------|------|
| CryptoNode | 加密/解密 | 对称与非对称加密操作 |
| WxPayNode | 微信支付集成 | 支付处理 |
| GitNode | Git 操作 | 仓库管理 |
| MavenNode | Maven 构建操作 | 项目构建自动化 |

## 🎨 可视化设计器

- **ReactFlow** 画布，拖拽式节点面板
- **Monaco Editor** 内联 Aviator 表达式编辑，语法高亮
- **条件构造器** — 可视化 UI 组合过滤表达式，无需编码
- **实时校验** — 节点配置错误在执行前内联提示

![规则流设计器](screenshot/ruleflow-designer.png)

## ⚡ 执行引擎

- **Akka Actor 调度** — 高并发、容错、非阻塞；CPU 密集与 IO 阻塞调度器分离
- **全局 Worker 路由池** — 按负载从 200 自动扩展到 2000 个 Actor
- **线程安全上下文** — `FlowContext` 管理跨并发节点的变量
- **错误策略** — 每节点可配重试、跳过、中止、降级
- **同步/异步模式** — 阻塞或即发即忘执行
- **执行追踪** — 完整审计日志，含耗时、变量快照、错误详情

### 规则引擎截图

| | |
|:---:|:---:|
| ![规则管理](screenshot/rules.png) | ![执行日志](screenshot/execution-logs.png) |
| *规则管理* | *执行追踪日志* |
| ![触发器](screenshot/triggers.png) | ![知识库](screenshot/knowledge-base.png) |
| *触发器配置* | *RAG 知识库* |

### 更多规则引擎截图

![节点类型](screenshot/NODES.png)

![规则引擎](screenshot/规则引擎0.png)

![条件构造](screenshot/条件构造.png)

![表达式编辑](screenshot/编辑表达式.png)

---

## 🤖 AI Agent（AgentScope 内核）

集成的 AI 助手把规则引擎升级为智能自动化平台。用自然语言对话，它自主推理、调用工具、返回结构化结果与产出文件。

### 运行架构

智能体由 AgentScope Java 的 `HarnessAgent` 驱动，**每次请求新建、用完即关**：会话上下文的连续性由 `(userId, sessionId)` 对应的状态存储保证（配置了 JDBC 分布式存储时跨实例共享），而不是靠复用实例。

```
用户消息
    │
    ▼
┌────────────────────────────────────────────────────┐
│  HarnessAgent（AgentScope 2.0.4，逐请求构建）        │
│                                                     │
│  ReAct 循环：思考 → 行动 → 观察                       │
│   ├─ Model 链：计量 → 5xx 重试 → 计费                │
│   ├─ Toolkit：60+ 内置工具 + 插件 + 外部 MCP          │
│   ├─ 中间件：权限 · 计划守卫 · 插话 · 上下文压缩        │
│   └─ 子智能体：agent_spawn / agent_send / agent_list  │
└────────────────────────────────────────────────────┘
    │
    ▼
SSE 事件流 + 产出文件
```

### 内置工具（60+）

工具按目录组装、按用户权限下发；插件工具与外部 MCP 工具随注册动态生效。

| 类别 | 代表工具 | 说明 |
|------|----------|------|
| **基础** | `get_current_time`、`memory_save/search/list/delete`、`list_skills`、`read_skill`、`write_file`、`download_file`、`ask_user_question`、`wait_for`、`schedule_task`、`cancel_schedule`、`list_schedules` | 时间、记忆、技能、产出、人机交互与调度 |
| **平台** | `read_uploaded_file`、`list_uploaded_files`、`pdf_read_text`、`pdf_to_image`、`fetch_url`、`read_cached_page`、`vision_understand`、`baidu_ocr`、`search_knowledge`、`list_knowledge_bases` | 文件/PDF、网页缓存、视觉与 OCR、知识库 |
| **数据库** | `list_db_connections`、`list_db_tables`、`describe_db_table`、`query_db`、`execute_db_write`、`execute_db_ddl` | 只读查询与需审批的写入/DDL；无可用数据源时整组不下发 |
| **规则流** | `list_ruleflows`、`get_ruleflow_definition`、`validate_ruleflow_json`、`execute_ruleflow`、`retry_ruleflow`、`query_ruleflow_result`、`query_execute_logs`、`get_execute_log_detail` | 发现、执行、结果查询与执行日志 |
| **站点** | `list_sites`、`create_site`、`update_site`、`read/write/delete_site_file`、`list_site_files`、`save_site_form`、`remove_site_form`、`query/aggregate_site_records` | 建站、文件编辑与表单数据统计 |
| **消息** | `list_message_channels`、`send_message` | 列出用户配置的推送通道并发送 |
| **框架注入** | `plan_enter`、`plan_write`、`plan_exit`、`todo_write`、`agent_spawn`、`agent_send`、`agent_list`、`task_output/list/cancel`、`wait_async_results`、`load_skill_through_path` | 由 AgentScope 计划模式 / 待办 / 子代理注入 |

> 插件工具（`plugin_*`）与外部 MCP 服务器工具由注册中心动态下发，不计入固定清单。

### 权限模式

会话级三档权限，控制每轮哪些工具需要人工确认：

| 模式 | 口径 |
|------|------|
| `FULL` | 完全访问：全部工具免审批（含 DDL），高风险由界面提示 |
| `AUTO` | 自动审批：全部工具自动通过，仅 DDL 强制人工确认（默认；空值按此处理） |
| `SELECTIVE` | 选择性审批：仅预选工具 + DDL 需人工确认，其余自动通过 |

### 计划模式与待办

- **计划模式** — 开启后智能体先只读探查并写出结构化计划（`plan_write`），`plan_exit` 由用户点击确认后才进入执行；没有落盘计划时不允许提交确认
- **待办** — 多步任务自动维护待办清单，全量替换、单叶子项处于进行中

### 子智能体

内置 6 个专业子代理，主代理通过 `agent_spawn` 委派、`agent_send` 追加任务：

| 子代理 | 职责 |
|--------|------|
| 探索者 explorer | 从大日志、长网页、宽表结构中定位事实并只回结论 |
| 数据分析 data-analyst | 查询数据库/站点数据，产出含 ECharts 图表的 HTML 报告 |
| 报告撰写 report-writer | 把确认的结论整理为 docx/pdf/pptx/md 交付文件 |
| 资料调研 research-analyst | 抓网页、检索知识库，汇总带来源引用的调研结论 |
| 规则流排查 ruleflow-investigator | 核对规则流定义与执行日志，定位失败节点与根因 |
| 文档解析 document-extractor | 解析 PDF/Office 文档与图片，提取结构化字段并标注不确定项 |

子代理声明可在管理端维护；是否放开写工具由当前权限策略决定。

### 技能

基于 Markdown 的技能定义（YAML 前置元数据：`name` / `description`），用于向系统提示词注入领域指令：

- **分层优先级** — 全局技能（管理员维护）→ 个人技能（用户维护），同名时个人覆盖全局
- **内置技能** — 记忆系统、向用户提问、工具使用指南默认生效；站点托管为可选内置技能
- 技能仅支持提示词与参考资料，不执行脚本

### 记忆与知识库

- **长期记忆** — 跨会话保存用户偏好、业务事实与操作流程，自动注入到后续回答；设容量上限，写入门槛由内置技能约束
- **RAG 知识库** — 本地 ONNX 向量模型（`paraphrase-multilingual-MiniLM-L12-v2`）语义检索；检索结果按文档归并并给出固定引用编号，正文支持 `[n]` 角标引用与时效提示

### 上下文计量与压缩

- **分项估算 + 总量校准** — 模型请求前估算上下文分项，用真实总量校准
- **比例压缩** — 接近窗口阈值（默认 72%）时自动摘要历史对话；空闲时支持手动压缩，摘要可见
- **窗口自学习** — 未配置模型窗口时按轮次兜底并双向学习实际窗口

### 交互增强

- **插话（interject）** — 运行中可向会话注入新指令或撤回
- **人工提问（HITL）** — `ask_user_question` 一次最多 5 题，页面底部弹面板逐题作答、一次性提交
- **挂起恢复** — `wait_for` 让智能体暂停等待外部事件（HTTP 回调 / 手动恢复），支持可配超时，恢复结论可回推 IM 会话
- **定时任务与自动化** — 一次性任务调度与恢复；无人值守自动化场景由 AgentX 执行

### 消息通道与路由

- **IM 通道** — 企业微信智能机器人与钉钉通道，支持文本/图片/文件双向收发、挂起恢复结论回推
- **消息路由** — 把入站消息路由到智能助手或规则流；群聊按责任人归属转轮，规则流路由提供拓扑图视图与匹配说明

### 使用分析与计费

- **使用分析** — 以失败为中心聚合工具调用与轮次数据，含原因码口径，缺数据日补 0 保证折线连续
- **LLM 计费与配额** — 按会话/用户追踪 prompt/completion/total Token 与费用，支持配额管控

### AI Agent 截图

| | |
|:---:|:---:|
| ![产出面板](screenshot/ai-agent-output.png) | ![技能管理](screenshot/ai-skills.png) |
| *产出面板与附件* | *内置与自定义技能* |
| ![记忆管理](screenshot/ai-memory.png) | ![模型提供方](screenshot/ai-provider.png) |
| *长期记忆管理* | *AI 提供方与模型配置* |
| ![MCP 服务](screenshot/mcp-servers.png) | ![消息通道](screenshot/message-channels.png) |
| *外部 MCP 服务集成* | *消息通道配置* |

---

## 🔌 扩展能力

### 插件系统

用 Java 编写自定义工具，打包为 ZIP，通过界面上传：

```
my-plugin/
├── plugin.json          # 名称、版本、描述
├── src/
│   └── com/example/MyToolHandler.java
└── lib/                 # 额外 JAR 依赖
```

插件在服务端编译，通过隔离的 ClassLoader 加载并在常驻 worker 池中执行，自动以工具形式注册到 AgentX；无需重启。已内置 SLS 日志、S3 对象存储、Rancher 运维、高德地图、RSS 订阅等示例插件。

### MCP

- **平台作为 MCP Server** — 将规则引擎能力以 MCP 工具对外暴露（Spring AI + MCP Java SDK，`STREAMABLE` 传输，API Key 鉴权）。对外白名单为规则流执行/结果查询/重试、只读管理、执行日志，以及受开关控制的知识库工具
- **平台作为 MCP 客户端** — 可接入外部 MCP 服务器，其工具动态下发给智能体；支持心跳重连与熔断
- 客户端配置见 [mcp.md](mcp.md)

### 技能

基于 Markdown 的技能定义，YAML 前置元数据：

```markdown
---
name: my-skill
builtin: false
description: 领域专用自定义技能
---

## 指令
1. 第一步...
2. 第二步...
```

技能分层加载：全局技能（管理员维护）→ 个人技能（用户维护），同名时个人覆盖全局；内置技能默认生效。技能仅支持提示词与参考资料，不执行脚本。

### 站点

部署独立网页，每站点独立 SQLite 数据层：

- CSP 沙箱隔离（可逐站点放开）
- 访问码门禁（公开/私有）
- 表单构建与数据收集、来源分组统计
- 内置后端函数

### 消息通道

8 个 Webhook 平台 + 邮件：

钉钉、飞书、企业微信、Slack、Discord、Telegram、Teams、通用 Webhook

---

## 🛠️ 技术栈

| 层 | 技术 | 版本 |
|----|------|------|
| **运行时** | Java | 21 (LTS) |
| **框架** | Spring Boot | 3.5.7 |
| **规则调度** | Akka Actor | 2.6.20 |
| **表达式** | Aviator | 5.4.3 |
| **AI Agent 内核** | AgentScope Java（core / harness / extensions） | 2.0.4 |
| **MCP** | Spring AI + MCP Java SDK | 1.1.8 / 0.18.3 |
| **持久化** | Spring Data JPA + MySQL 8.0 | — |
| **缓存** | Redis | — |
| **消息队列** | RabbitMQ / Kafka / MQTT / RocketMQ | — |
| **Embedding** | 本地 ONNX (paraphrase-multilingual-MiniLM-L12-v2) | — |
| **向量存储** | MySQL 向量列 + 余弦相似度 | — |

---

## ⚙️ 配置体系

三层配置，优先级自上而下：

```
代码默认值  →  config-defaults.yml（部署基线）  →  rule_flow_sys_config（数据库，运行期权威）
```

- 数据库配置在管理台保存后立即生效，并在 30 秒内跨实例传播
- 启动期冻结项（CORS、目录、密钥、部署拓扑、调度表达式、安全边界）在 `application.yml` 中固化，不参与热改

---

## 🚀 快速开始

### 环境要求

- JDK 21+
- Maven 3.6+
- MySQL 8.0+
- Redis（可选，缓存节点需要）

### 1. 克隆项目

```bash
git clone https://github.com/threefish/rule-engine.git
cd rule-engine
```

### 2. 配置数据库

编辑 `service-runner/src/main/resources/application.yml`：

```yaml
spring:
  datasource:
    url: "${RULE_DB_URL:jdbc:mysql://127.0.0.1:3306/rule?useUnicode=true&characterEncoding=UTF-8}"
    username: ${RULE_DB_USERNAME:root}
    password: ${RULE_DB_PASSWORD:123456}
```

### 3. 构建与启动

```bash
mvn clean package -DskipTests
java -jar service-runner/target/service-runner-0.0.1-SNAPSHOT.jar
```

### 4. 访问

- **前端**: http://localhost:8080（控制台输出访问地址）
- **默认管理员**: `superadmin` / `superadmin`（首次登录强制修改）
- **OpenAPI**: http://localhost:8080/openapi/v1/ruleflow
- **MCP 端点**: http://localhost:8080/mcp

> 生产部署前请先按 [SECURITY_CHECKLIST.md](SECURITY_CHECKLIST.md) 覆盖默认密钥。

### 使用示例

**嵌入式调用（Java）**

```java
RuleFlowExcuteService ruleFlowExcuteService = ...; // 获取服务实例
Map<String, Object> variables = new HashMap<>();   // 设置输入变量
variables.put("age", 18);
variables.put("score", 85);

ExcuteRuleFlow request = new ExcuteRuleFlow();
request.setKey("myRuleKey");       // 规则流程的唯一标识
request.setVariables(variables);   // 输入变量
request.setAsyncExcute(false);     // 同步执行

ExcuteRuleFlowResult result = ruleFlowExcuteService.startFlow(request);

// 处理执行结果
if (result.isSuccess()) {
    System.out.println("规则执行成功！");
    System.out.println("执行结果：" + result.getResponse());
} else {
    System.out.println("规则执行失败：" + result.getErrorMessage());
}
```

**REST API 调用**

```bash
curl -X POST \
  -H "Authorization: YOUR_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"key": "myRuleKey", "requestId": "1111111", "variables": {"key1": "value1", "key2": "value2"}}' \
  http://host:port/openapi/v1/ruleflow/excute
```

---

## 🔐 安全

- **JWT 认证** — HS256 令牌 + 版本追踪 + Refresh Token 轮换
- **登录安全** — 验证码（默认失败后出现）、失败限速与口令强度策略
- **API Key 授权** — 按 Key 粒度权限控制，MCP 凭证与「服务授权」统一
- **规则流权限** — 基于角色的流程级访问控制与用户归属校验
- **凭据加密** — AES 加密存储 + 密钥轮换
- **敏感数据脱敏** — 日志与 API 响应中自动脱敏 PII
- **SQL 注入与 SSRF 防护** — 全链路参数化查询，出站请求地址校验
- **CSP 沙箱** — 用户部署站点的内容安全隔离

---

## 🔧 部署模式

| 模式 | 说明 |
|------|------|
| **单实例** | 默认。AgentX 会话/事件已落库可重启恢复；实时 SSE 推送、运行态、本地锁与缓存仍在进程内。 |
| **集群** | 仅设 `rule.deployment.mode=cluster` 会**启动失败**，必须同时显式设 `rule.deployment.allow-unsafe-cluster=true`（接受风险）。AgentX 用 JDBC 分布式存储 + `agentx_event` 重放，配置 30 秒内收敛；但仍需粘性会话，且实时推送、取消标记、并发/配额计数不跨实例。详见 [SECURITY_CHECKLIST.md](SECURITY_CHECKLIST.md) 第 1 节。 |
| **嵌入式** | 作为库引入你的 Spring Boot 应用。 |

---

## 🎯 适用场景

✅ **适用场景（高并发、快速决策、复杂条件）**

| 场景 | 核心特点 | 示例 |
|------|----------|------|
| 实时风险评估 | 毫秒级多维度并行判断 | 信贷审批：同时检查信用分数、工作年限、负债率等规则 |
| 复杂费用核算 | 多条件分支、复杂计算 | 订单折扣：同时计算会员折扣、地区运费、满减活动 |
| 动态营销推荐 | 短时间触发个性化动作 | App 推送：判断登录时间、购物车状态，推送相应消息 |
| 业务规则管理 | 规则与代码分离 | 保险理赔：根据类型、金额、等级自动计算 |
| 合规性检查 | 多维度合规检查 | 金融交易：反洗钱、反欺诈、合规性检查 |
| AI 驱动运维 | 智能体通过自然语言执行多步任务 | 运维助手：查询数据库、发送告警、生成报告 |
| 智能客服 | 知识库 RAG + 技能驱动对话 | 客服机器人：基于内部文档回答问题，通过消息通道升级 |

❌ **不适用场景（事务性、人工干预）**

| 场景 | 核心特点 | 示例 |
|------|----------|------|
| 人工审批流 | 需要长时间等待人工输入 | 员工报销：等待财务审核、领导签字 |

---

## 📋 开发规范

- **代码风格**：遵循阿里巴巴 Java 开发规范
- **命名规范**：采用驼峰命名法，清晰表达变量和方法的含义
- **注释规范**：关键代码添加详细注释，便于理解和维护
- **测试规范**：编写单元测试和集成测试，确保代码质量

---

## 🤝 贡献指南

欢迎大家参与贡献，共同完善规则引擎项目！

1. Fork 本仓库
2. 创建功能分支 (`git checkout -b feature/AmazingFeature`)
3. 提交更改 (`git commit -m 'Add some AmazingFeature'`)
4. 推送到分支 (`git push origin feature/AmazingFeature`)
5. 打开 Pull Request

---

## 📄 许可证

本项目采用 Apache 2.0 许可证，详见 [LICENSE](LICENSE) 文件。

---

## 📞 联系方式

**作者**：黄川 (huchuc@vip.qq.com)

**GitHub**：https://github.com/threefish/rule-engine

**前端项目**：https://github.com/threefish/rule-engine-web

---

**如果您觉得这个项目有帮助，请给个 Star ⭐ 支持一下！**

---

*持续更新中...*
