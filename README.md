# XJ-Rule Engine

🔥 **High-Performance, High-Concurrency, Visualized Enterprise Rule Engine + AI Agent Dual-Core Platform** 🔥

Dual-core driven: the **Rule Engine** handles visual business rule design and high-concurrency execution, while the **AI Agent** enables intelligent automation through natural language. Built on Java 21, the Akka Actor model, and the Aviator expression engine — the rule engine covers 41 node types across flow control, data processing, decision logic, message queues, and AI generation; the AI Agent core is built on Alibaba's open-source **AgentScope Java (2.0.4)**, dispatching 60+ built-in tools through a ReAct loop with plan mode, subagents, context compaction, and three-tier permissions.

[![GitHub stars](https://img.shields.io/github/stars/threefish/rule-engine.svg?style=social&label=Star)](https://github.com/threefish/rule-engine)
[![GitHub forks](https://img.shields.io/github/forks/threefish/rule-engine.svg?style=social&label=Fork)](https://github.com/threefish/rule-engine)
[![License](https://img.shields.io/badge/license-Apache%202.0-blue.svg)](LICENSE)

English | [简体中文](README_ZH.md)

**[Get the Frontend Source](https://github.com/threefish/rule-engine-web)**

## Screenshots

| | |
|:---:|:---:|
| ![AI Agent Chat](screenshot/ai-agent-chat.png) | ![Ruleflow Designer](screenshot/ruleflow-designer.png) |
| *AI Agent — tool calls, streaming, context metering* | *Visual ruleflow designer (ReactFlow + Monaco)* |
| ![Dashboard](screenshot/automation.png) | ![LLM Usage](screenshot/llm-usage.png) |
| *Dashboard — execution stats at a glance* | *LLM usage analytics — token cost tracking* |

---

## ✨ Core Features

### Rule Engine

- **🚀 High-Performance Scheduling** — Akka Actor model for high-concurrency, asynchronous, fault-tolerant rule flow scheduling; global Worker router pool scales on demand (initial 200, max 2000)
- **🎨 Visual Design** — Intuitive rule definition and flow orchestration UI; ReactFlow canvas + Monaco editor + visual condition builder
- **⚡ Flexible Expression Engine** — Aviator-based complex condition combinations, multiple operators, Decimal high-precision calculation, rich custom function extensions
- **🔄 High-Reliability Execution** — Complete error-handling strategies, automatic retry, thread-safe FlowContext, sync/async execution modes
- **📦 41 Node Types** — Covering flow control, data processing, rule decisions, message queues, file operations, AI capabilities, and more
- **🔌 Multiple Triggers** — Manual, scheduled (Quartz), message queue (RabbitMQ/Kafka/MQTT), dynamic URL and OpenAPI
- **📊 Full Observability** — Execution logs, trace logs, debug mode, performance monitoring, exception monitoring, audit logs

### AI Agent (Powered by AgentScope Java)

- **🤖 AgentScope Core** — The agent is driven by `HarnessAgent` from Alibaba's open-source AgentScope Java (`agentscope-core` / `harness` / `extensions`), built per request and closed after use
- **🔄 ReAct Loop** — Think → Act → Observe with automatic tool dispatch and result integration, streaming events supported
- **🧰 60+ Built-in Tools** — Rule flows, database, files & PDF, web, vision/OCR, knowledge base, memory, sites, messaging, subagents and tasks — all callable via natural language
- **📋 Plan Mode & Todos** — Emits a structured plan first and executes only after user confirmation; multi-step tasks automatically maintain a todo list
- **✅ Three-Tier Permissions** — `FULL` (full access), `AUTO` (auto-approve, DDL still requires human confirmation), `SELECTIVE` (approve selected tools)
- **🧑‍🤝‍🧑 Subagents** — 6 built-in specialized agents (explorer, data analyst, report writer, research analyst, ruleflow investigator, document extractor) with `agent_spawn` delegation
- **🧠 Memory & Knowledge** — Cross-session long-term memory + RAG knowledge base (document-level citations, freshness hints)
- **🔌 MCP & Plugins** — Platform capabilities exposed via MCP Server; custom Java plugins (ZIP upload, no restart)
- **💬 IM Channels** — WeCom AI Bot and DingTalk channels, with messages routed to the assistant or rule flows

---

## 🧩 System Architecture & Modules

The backend is a multi-module Maven project layered as "engine → business → agent → runner":

| Module | Responsibility |
|--------|----------------|
| **engine** | Rule engine core: node definitions & validation, Aviator expressions, Akka Actor runtime, FlowContext, execution tracing |
| **service-rule** | Rule business & admin plane: rule flows / triggers / logs, auth & authorization, MCP Server, plugins, sites, knowledge base, message channels & routing, IM channels |
| **service-agent** | AI Agent (AgentX): AgentScope kernel assembly, tool catalogs, skills, memory, subagents, context compaction, sessions & event streaming |
| **service-runner** | Bootstrap module (executable fat jar): Spring Boot main class, configuration, embedded frontend static assets, integration tests |

```
                        ┌───────────────────────── service-runner ─────────────────────────┐
                        │  Spring Boot bootstrap · 3-layer config · static assets · jobs   │
                        └───────────────┬───────────────────────────┬──────────────────────┘
                                        │                           │
                     ┌──────────────────▼──────────┐   ┌────────────▼─────────────────────┐
                     │        service-rule         │   │          service-agent           │
                     │  Ruleflows · Triggers · Logs │   │  AgentScope HarnessAgent assembly│
                     │  Auth · MCP Server           │   │  Tools · Skills · Memory · Agents │
                     │  Plugins · Sites · Messaging  │   │  Compaction · Sessions · SSE      │
                     └──────────────┬──────────────┘   └────────────┬─────────────────────┘
                                    │                              │
                                    └──────────────┬───────────────┘
                                                   │
                                     ┌─────────────▼─────────────┐
                                     │          engine           │
                                     │  Akka Actor scheduling ·   │
                                     │  Node behaviors · Aviator  │
                                     │  FlowContext               │
                                     └───────────────────────────┘
```

---

## 📦 Node Types (41)

The system provides **41 node types** covering common business scenarios:

### Flow Control Nodes

| Node Type | Description | Features |
|-----------|-------------|----------|
| StartNode | Rule flow entry point | Supports multiple trigger modes (manual, scheduled, message queue) |
| EndNode | Rule flow termination point | Marks process branch end |
| SequenceConnNode | Sequence connection node | Supports condition judgment on edges |
| ExclusiveGatewayNode | Exclusive gateway | Selects the first matching branch by priority |
| ParallelGatewayNode | Parallel gateway | Triggers all subsequent branches simultaneously |
| InclusiveGatewayNode | Inclusive gateway | Supports multi-branch convergence |
| LoopNode | Loop node | Iterates over collection to execute sub-process |
| DelayWaitNode | Delay wait node | Supports delayed execution |

### Data Processing Nodes

| Node Type | Description | Implementation |
|-----------|-------------|----------------|
| AssignmentNode | Variable assignment | Aviator expression |
| DBNode | Database operations | Nutz DAO framework |
| RedisNode | Redis cache operations | Jedis client, covering common operations (STRING/HASH/LIST/SET/ZSET, etc.) |
| CSVNode | CSV file read/write | Hutool utility |
| ExcelReadNode | Excel reading | Apache POI |
| ExcelWriteNode | Excel writing | Apache POI |
| WordNode | Word document generation | Apache POI (XWPF) |
| PdfNode | PDF document generation | PDF library |

### Rule Decision Nodes

| Node Type | Description | Features |
|-----------|-------------|----------|
| RuleSetNode | Rule set judgment | Supports loop, conditional branch, action execution |
| ScoringCardNode | Scoring card calculation | Supports weight calculation, score aggregation |
| DecisionTablesNode | Decision table matching | Tabular rule matching |
| DmnDecisionTableNode | DMN decision table | Supports DMN specification |

### Interface & Network Nodes

| Node Type | Description | Features |
|-----------|-------------|----------|
| HttpNode | HTTP request | Supports multiple timeout configurations, response condition judgment |
| FunctionNode | Custom expression | Aviator script execution |
| ShellNode | Shell command execution | Local shell commands |
| SshNode | SSH remote command execution | JSch library |
| DownloadFileNode | HTTP file download | Download files from URLs |
| FTPNode | FTP file transfer | Apache Commons Net |
| EmailNode | Email sending | Supports HTML/plain text, attachments, SSL |

### Message Queue & Notification Nodes

| Node Type | Description | Features |
|-----------|-------------|----------|
| RabbitMQNode | RabbitMQ message sending | Supports multiple exchange types |
| KafkaNode | Kafka message sending | Supports partitioning, message acknowledgment mode |
| MQTTNode | MQTT message publishing | Supports QoS configuration |
| RocketMQNode | RocketMQ message sending | Alibaba message queue |
| DingTalkNode | DingTalk notification | Webhook robot messages |
| FeishuNode | Feishu (Lark) notification | Webhook robot messages |

### AI Nodes

| Node Type | Description | Supported Platforms |
|-----------|-------------|---------------------|
| AITextNode | AI text generation | Deepseek, Volcengine |
| AIImageNode | AI image generation | Gemini, Volcengine |
| AITTSNode | AI text-to-speech | Gemini |
| OcrNode | OCR image recognition | Multi-platform support |

### Utility Nodes

| Node Type | Description | Features |
|-----------|-------------|----------|
| CryptoNode | Encryption/decryption | Symmetric and asymmetric crypto operations |
| WxPayNode | WeChat Pay integration | Payment processing |
| GitNode | Git operations | Repository management |
| MavenNode | Maven build operations | Project build automation |

## 🎨 Visual Designer

- **ReactFlow** canvas with drag-and-drop node palette
- **Monaco Editor** for inline Aviator expression editing with syntax highlighting
- **Condition Builder** — visual UI for composing filter expressions without code
- **Real-time Validation** — node configuration errors shown inline before execution

![Ruleflow Designer](screenshot/ruleflow-designer.png)

## ⚡ Execution Engine

- **Akka Actor scheduling** — high-concurrency, fault-tolerant, non-blocking; separate CPU-bound and IO-blocking dispatchers
- **Global Worker router pool** — auto-scales from 200 to 2000 actors based on load
- **Thread-safe Context** — `FlowContext` manages variables across concurrent nodes
- **Error Strategies** — retry, skip, abort, fallback per node
- **Sync/Async Modes** — blocking or fire-and-forget execution
- **Execution Trace** — full audit log with timing, variable snapshots, and error details

### Rule Engine Screenshots

| | |
|:---:|:---:|
| ![Rules](screenshot/rules.png) | ![Execution Logs](screenshot/execution-logs.png) |
| *Rule management* | *Execution trace logs* |
| ![Triggers](screenshot/triggers.png) | ![Knowledge Base](screenshot/knowledge-base.png) |
| *Trigger configuration* | *RAG knowledge base* |

### More Rule Engine Screenshots

![Node Types](screenshot/NODES.png)

![Rule Engine](screenshot/规则引擎0.png)

![Condition Builder](screenshot/条件构造.png)

![Expression Editor](screenshot/编辑表达式.png)

---

## 🤖 AI Agent (AgentScope Core)

The integrated AI assistant upgrades the rule engine into an intelligent automation platform. Chat in natural language — it reasons autonomously, calls tools, and returns structured results and output files.

### Runtime Architecture

The agent is driven by AgentScope Java's `HarnessAgent`, **built per request and closed after use**: conversation continuity is guaranteed by the state store keyed on `(userId, sessionId)` (shared across instances when JDBC distributed storage is configured), not by reusing agent instances.

```
User Message
    │
    ▼
┌────────────────────────────────────────────────────┐
│  HarnessAgent (AgentScope 2.0.4, per-request)       │
│                                                     │
│  ReAct loop: Think → Act → Observe                   │
│   ├─ Model chain: metering → 5xx retry → billing    │
│   ├─ Toolkit: 60+ built-in tools + plugins + MCP    │
│   ├─ Middleware: permission · plan guard ·           │
│   │              interject · context compaction     │
│   └─ Subagents: agent_spawn / agent_send / agent_list│
└────────────────────────────────────────────────────┘
    │
    ▼
SSE event stream + output files
```

### Built-in Tools (60+)

Tools are assembled by catalog and dispatched according to user permissions; plugin tools and external MCP tools take effect dynamically upon registration.

| Category | Representative Tools | Description |
|----------|----------------------|-------------|
| **Basic** | `get_current_time`, `memory_save/search/list/delete`, `list_skills`, `read_skill`, `write_file`, `download_file`, `ask_user_question`, `wait_for`, `schedule_task`, `cancel_schedule`, `list_schedules` | Time, memory, skills, output files, human interaction, scheduling |
| **Platform** | `read_uploaded_file`, `list_uploaded_files`, `pdf_read_text`, `pdf_to_image`, `fetch_url`, `read_cached_page`, `vision_understand`, `baidu_ocr`, `search_knowledge`, `list_knowledge_bases` | Files/PDF, web cache, vision & OCR, knowledge base |
| **Database** | `list_db_connections`, `list_db_tables`, `describe_db_table`, `query_db`, `execute_db_write`, `execute_db_ddl` | Read-only queries and approval-gated writes/DDL; whole group withheld when no datasource is available |
| **Rule Flow** | `list_ruleflows`, `get_ruleflow_definition`, `validate_ruleflow_json`, `execute_ruleflow`, `retry_ruleflow`, `query_ruleflow_result`, `query_execute_logs`, `get_execute_log_detail` | Discovery, execution, result query, execution logs |
| **Site** | `list_sites`, `create_site`, `update_site`, `read/write/delete_site_file`, `list_site_files`, `save_site_form`, `remove_site_form`, `query/aggregate_site_records` | Site creation, file editing, form data statistics |
| **Message** | `list_message_channels`, `send_message` | List user-configured channels and send messages |
| **Framework-Injected** | `plan_enter`, `plan_write`, `plan_exit`, `todo_write`, `agent_spawn`, `agent_send`, `agent_list`, `task_output/list/cancel`, `wait_async_results`, `load_skill_through_path` | Injected by AgentScope plan mode / todos / subagents |

> Plugin tools (`plugin_*`) and external MCP server tools are delivered dynamically by the registry and are not counted in the fixed list.

### Permission Modes

Three session-level permission tiers control which tools require human confirmation each turn:

| Mode | Policy |
|------|--------|
| `FULL` | Full access: all tools approval-free (including DDL); high-risk actions flagged in the UI |
| `AUTO` | Auto-approve: all tools pass automatically, only DDL requires human confirmation (default; empty values fall back to this) |
| `SELECTIVE` | Selective approval: only pre-selected tools plus DDL require human confirmation; the rest auto-pass |

### Plan Mode & Todos

- **Plan mode** — When enabled, the agent first explores read-only and writes a structured plan (`plan_write`); execution begins only after the user confirms `plan_exit`. Confirmation is rejected if no plan has been persisted.
- **Todos** — Multi-step tasks automatically maintain a todo list, replaced in full, with a single leaf item in progress.

### Subagents

6 built-in specialized agents; the main agent delegates via `agent_spawn` and appends tasks via `agent_send`:

| Subagent | Responsibility |
|----------|----------------|
| explorer | Locate facts in large logs, long web pages, and wide table schemas; return conclusions only |
| data-analyst | Query database/site data and produce HTML reports with ECharts charts |
| report-writer | Turn confirmed conclusions into docx/pdf/pptx/md deliverables |
| research-analyst | Fetch web pages, search the knowledge base, and summarize findings with source citations |
| ruleflow-investigator | Cross-check ruleflow definitions against execution logs; locate failed nodes and root causes |
| document-extractor | Parse PDF/Office documents and images, extract structured fields, and flag uncertain items |

Subagent declarations can be maintained in the admin console; whether write tools are exposed is governed by the current permission policy.

### Skills

Markdown-based skill definitions (YAML frontmatter: `name` / `description`) inject domain instructions into the system prompt:

- **Layered priority** — global skills (admin-maintained) → personal skills (user-maintained); personal overrides global on name collision
- **Built-in skills** — memory system, asking the user questions, and tool-use guide are active by default; site-hosted skills are optional built-ins
- Skills only provide prompts and reference material; they do not execute scripts

### Memory & Knowledge Base

- **Long-term memory** — Cross-session storage of user preferences, business facts, and workflows, auto-injected into later answers; capacity-capped, with write thresholds governed by built-in skills
- **RAG knowledge base** — Local ONNX embedding model (`paraphrase-multilingual-MiniLM-L12-v2`) for semantic retrieval; results grouped by document with fixed citation numbers, `[n]` superscripts in the answer, and freshness hints

### Context Metering & Compaction

- **Per-item estimation + total calibration** — Estimate context components before model requests, calibrated by the real total
- **Ratio compaction** — Auto-summarize conversation history near the window threshold (default 72%); manual compaction available when idle, with a visible summary
- **Window self-learning** — When no model window is configured, fall back by turn count and learn the actual window in both directions

### Interaction Enhancements

- **Interject** — Inject new instructions into a running session or retract them
- **Human-in-the-loop (HITL)** — `ask_user_question` asks up to 5 questions at once, answered one by one in a bottom panel and submitted together
- **Suspend & resume** — `wait_for` pauses the agent to await external events (HTTP callbacks / manual resume) with a configurable timeout; resume conclusions can be pushed back to IM sessions
- **Scheduled tasks & automation** — One-off task scheduling and recovery; unattended automation scenarios are handled by AgentX

### Message Channels & Routing

- **IM channels** — WeCom AI Bot and DingTalk, with bidirectional text/image/file transfer and resume conclusions pushed back
- **Message routing** — Route inbound messages to the assistant or rule flows; group chats rotate by responsible owner, and flow routing offers a topology view with match explanations

### Usage Analytics & Billing

- **Usage analytics** — Failure-centric aggregation of tool calls and turn data with reason-code semantics; missing days filled with zeros to keep trend lines continuous
- **LLM billing & quotas** — Track prompt/completion/total tokens and cost per session/user, with quota controls

### AI Agent Screenshots

| | |
|:---:|:---:|
| ![Output Panel](screenshot/ai-agent-output.png) | ![Agent Skills](screenshot/ai-skills.png) |
| *Output panel with artifacts* | *Built-in and custom skills* |
| ![Agent Memory](screenshot/ai-memory.png) | ![Model Provider](screenshot/ai-provider.png) |
| *Long-term memory management* | *AI provider and model configuration* |
| ![MCP Servers](screenshot/mcp-servers.png) | ![Message Channels](screenshot/message-channels.png) |
| *External MCP server integration* | *Message channel configuration* |

---

## 🔌 Extensibility

### Plugin System

Build custom tools in Java, package as ZIP, upload through the UI:

```
my-plugin/
├── plugin.json          # name, version, description
├── src/
│   └── com/example/MyToolHandler.java
└── lib/                 # additional JAR dependencies
```

Plugins are compiled server-side, loaded through isolated ClassLoaders, and executed in a resident worker pool. They auto-register with AgentX as tools — no restart required. Built-in example plugins cover SLS logs, S3 object storage, Rancher operations, AMap, and RSS feeds.

### MCP

- **Platform as MCP Server** — Rule engine capabilities exposed as MCP tools (Spring AI + MCP Java SDK, `STREAMABLE` transport, API-key auth). The public whitelist covers ruleflow execution/result/retry, read-only management, execution logs, and feature-gated knowledge tools.
- **Platform as MCP Client** — Connect to external MCP servers whose tools are dynamically dispatched to the agent; heartbeat reconnection and circuit breaking supported.
- Client configuration: see [mcp.md](mcp.md)

### Skills

Markdown-based skill definitions with YAML frontmatter:

```markdown
---
name: my-skill
builtin: false
description: Custom skill for domain-specific tasks
---

## Instructions
1. Step one...
2. Step two...
```

Skills load in layers: global (admin-maintained) → personal (user-maintained), personal overrides global on name collision; built-ins are active by default. Skills only provide prompts and reference material; they do not execute scripts.

### Sites

Deploy standalone web pages, each with its own SQLite data layer:

- CSP sandbox isolation (can be relaxed per site)
- Access code gating (public/private)
- Form builder with data collection and source-grouped statistics
- Built-in backend functions

### Message Channels

8 webhook platforms + Email:

DingTalk, Feishu, WeCom, Slack, Discord, Telegram, Teams, Generic Webhook

---

## 🛠️ Technology Stack

| Layer | Technology | Version |
|-------|-----------|---------|
| **Runtime** | Java | 21 (LTS) |
| **Framework** | Spring Boot | 3.5.7 |
| **Rule Scheduling** | Akka Actor | 2.6.20 |
| **Expression** | Aviator | 5.4.3 |
| **AI Agent Core** | AgentScope Java (core / harness / extensions) | 2.0.4 |
| **MCP** | Spring AI + MCP Java SDK | 1.1.8 / 0.18.3 |
| **Persistence** | Spring Data JPA + MySQL 8.0 | — |
| **Cache** | Redis | — |
| **Message Queue** | RabbitMQ / Kafka / MQTT / RocketMQ | — |
| **Embedding** | Local ONNX (paraphrase-multilingual-MiniLM-L12-v2) | — |
| **Vector Store** | MySQL vector columns + cosine similarity | — |

---

## ⚙️ Configuration

Three configuration layers, highest priority last:

```
Code Defaults  →  config-defaults.yml (deployment baseline)  →  rule_flow_sys_config (DB, runtime authority)
```

- DB config takes effect immediately when saved in the admin console and propagates across instances within 30 seconds
- Startup-frozen items (CORS, directories, secrets, deployment topology, scheduling expressions, security boundaries) are fixed in `application.yml` and are not hot-reloadable

---

## 🚀 Quick Start

### Prerequisites

- JDK 21+
- Maven 3.6+
- MySQL 8.0+
- Redis (optional, for cache nodes)

### 1. Clone

```bash
git clone https://github.com/threefish/rule-engine.git
cd rule-engine
```

### 2. Configure Database

Edit `service-runner/src/main/resources/application.yml`:

```yaml
spring:
  datasource:
    url: "${RULE_DB_URL:jdbc:mysql://127.0.0.1:3306/rule?useUnicode=true&characterEncoding=UTF-8}"
    username: ${RULE_DB_USERNAME:root}
    password: ${RULE_DB_PASSWORD:123456}
```

### 3. Build & Run

```bash
mvn clean package -DskipTests
java -jar service-runner/target/service-runner-0.0.1-SNAPSHOT.jar
```

### 4. Access

- **Frontend**: http://localhost:8080 (the URL is printed in the console)
- **Default Admin**: `superadmin` / `superadmin` (password change forced on first login)
- **OpenAPI**: http://localhost:8080/openapi/v1/ruleflow
- **MCP Endpoint**: http://localhost:8080/mcp

> Before production deployment, override the default secrets as described in [SECURITY_CHECKLIST.md](SECURITY_CHECKLIST.md).

### Usage Examples

**Embedded (Java)**

```java
RuleFlowExcuteService ruleFlowExcuteService = ...; // Get service instance
Map<String, Object> variables = new HashMap<>();   // Set input variables
variables.put("age", 18);
variables.put("score", 85);

ExcuteRuleFlow request = new ExcuteRuleFlow();
request.setKey("myRuleKey");       // Unique identifier of the rule flow
request.setVariables(variables);   // Input variables
request.setAsyncExcute(false);     // Synchronous execution

ExcuteRuleFlowResult result = ruleFlowExcuteService.startFlow(request);

// Process execution result
if (result.isSuccess()) {
    System.out.println("Rule execution successful!");
    System.out.println("Result: " + result.getResponse());
} else {
    System.out.println("Rule execution failed: " + result.getErrorMessage());
}
```

**REST API**

```bash
curl -X POST \
  -H "Authorization: YOUR_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"key": "myRuleKey", "requestId": "1111111", "variables": {"key1": "value1", "key2": "value2"}}' \
  http://host:port/openapi/v1/ruleflow/excute
```

---

## 🔐 Security

- **JWT Authentication** — HS256 tokens with version tracking and refresh token rotation
- **Login Security** — CAPTCHA (after failures by default), failure rate limiting, password strength policy
- **API Key Authorization** — per-key permission scoping; MCP credentials unified with "Service Authorization"
- **Rule Flow Permissions** — role-based flow-level access control and ownership checks
- **Credential Encryption** — AES-encrypted storage with key rotation
- **Sensitive Data Masking** — automatic PII redaction in logs and API responses
- **SQL Injection & SSRF Protection** — parameterized queries throughout, outbound request address validation
- **CSP Sandbox** — content security isolation for user-deployed sites

---

## 🔧 Deployment Modes

| Mode | Description |
|------|-------------|
| **Single Instance** | Default. AgentX sessions/events are persisted and recoverable after restart; realtime SSE push, run state, local locks, and caches remain in-process. |
| **Cluster** | Setting only `rule.deployment.mode=cluster` causes **startup failure**; you must also explicitly set `rule.deployment.allow-unsafe-cluster=true` (accepting the risk). AgentX uses JDBC distributed storage + `agentx_event` replay, config converges within 30s; still requires sticky sessions, and realtime push, cancel flags, and concurrency/quota counters do not span instances. See [SECURITY_CHECKLIST.md](SECURITY_CHECKLIST.md) section 1. |
| **Embedded** | Include as a library in your Spring Boot application. |

---

## 🎯 Application Scenarios

✅ **Applicable (High Concurrency, Fast Decisions, Complex Conditions)**

| Scenario | Core Features | Example |
|----------|---------------|---------|
| Real-time Risk Assessment | Millisecond-level multi-dimensional parallel judgment | Credit Approval: check credit score, work experience, debt ratio rules simultaneously |
| Complex Cost Calculation | Multi-condition branches, complex calculation | Order Discount: compute member discount, regional shipping, promotions together |
| Dynamic Marketing Recommendations | Short-time triggered personalized actions | App Push: judge login time and cart status, push corresponding messages |
| Business Rule Management | Separation of rules from code | Insurance Claims: auto-calculate by type, amount, customer level |
| Compliance Checking | Multi-dimensional compliance checks | Financial Transactions: AML, anti-fraud, compliance checks |
| AI-Powered Operations | Agent executes multi-step tasks via natural language | Ops Assistant: query DB, send alerts, generate reports through conversation |
| Intelligent Customer Service | Knowledge base RAG + skill-driven dialogue | Support Bot: answer from internal docs, escalate via message channels |

❌ **Not Applicable (Transactional, Manual Intervention)**

| Scenario | Core Features | Example |
|----------|---------------|---------|
| Manual Approval Flow | Requires long waits for human input | Employee Reimbursement: waiting for finance review, leadership signature |

---

## 📋 Development Specifications

- **Code Style**: Follows Alibaba Java Development Guidelines
- **Naming**: camelCase naming, clearly expressing the meaning of variables and methods
- **Comments**: Detailed comments on key code for easy understanding and maintenance
- **Testing**: Unit tests and integration tests to ensure code quality

---

## 🤝 Contributing

Contributions are welcome!

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit your changes (`git commit -m 'Add some AmazingFeature'`)
4. Push to the branch (`git push origin feature/AmazingFeature`)
5. Open a Pull Request

---

## 📄 License

Apache 2.0 — see [LICENSE](LICENSE).

---

## 📞 Contact

**Author**: Huang Chuan (huchuc@vip.qq.com)

**GitHub**: https://github.com/threefish/rule-engine

**Frontend Project**: https://github.com/threefish/rule-engine-web

---

**If you find this project helpful, please give it a Star ⭐!**

---

*Continuously updated...*
