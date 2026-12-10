# AgentX 上下文压缩方案

> 更新日期：2026-11-26  
> 适用范围：当前 `/agentx` 对话链路，基于 AgentScope Java 2.0.4。  
> 结论：项目采用**本地估算校准 + 历史摘要 + 安全保留尾部消息**的混合压缩方案，并提供自动压缩、空闲手动压缩和上下文超限后的压缩重试三条路径。

## 1. 方案总览

正常推理时，框架内置压缩的触发阈值被设为 `Integer.MAX_VALUE`，实际压缩由项目中间件 `AgentXCompactionMiddleware` 决定；摘要生成和消息切分复用框架 `ConversationCompactor`，项目负责触发决策、状态写回、UI 投影和事件广播。

```text
模型调用前
  └─ AgentXCompactionMiddleware
       ├─ 子代理 / 审批或等待恢复回合：跳过压缩
       ├─ 达到自动压缩条件：摘要早期历史 + 保留尾部 → 替换当前上下文
       └─ 未达到条件：正常调用模型
            └─ 模型报上下文超限：下调有效窗口 → 强制压缩 → 重试一次

会话完全空闲
  └─ POST /api/agentx/chat/compress
       └─ CAS 写回 AgentState → 写摘要投影 → 返回结果并广播事件
```

三条压缩路径共用 `AgentXCompactionService`，区别只在触发条件、保留尾部条数和状态写回方式。

## 2. 触发与执行路径

### 2.1 自动压缩

自动压缩在每次 Reasoning 模型调用前判断，默认参数如下。

| 条件 | 当前默认值 | 说明 |
|---|---:|---|
| 总开关 | `enabled=true` | 关闭后不注册自动压缩中间件，手动压缩接口也拒绝执行 |
| 最少对话消息数 | `minMessages=6` | 不含 system 消息 |
| 自动保留尾部 | `keepMessages=12` | 实际切点还可能被框架安全边界调整 |
| 触发比例 | `ratio=0.72` | 仅模型管理配置了上下文窗口时启用比例判断 |
| 无窗口时用户轮次阈值 | `turnThreshold=25` | 摘要消息也会按 USER 计入 |
| 再次压缩的最小新增量 | `minNewTokens=10000` | 仅比例压缩分支使用 |
| 兜底窗口 | `fallbackWindow=128000` | 用于展示和超限自愈，不用于启用比例压缩 |

**模型配置了窗口时：**

```text
conversationSize >= 6
且 conversationSize > 12
且 round(本地全量估算 × 校准系数) >= floor(有效窗口 × 0.72)
且（本轮尚未压缩过 或 当前估算 - 上次压缩后估算 >= 10000）
```

有效窗口优先级为：`会话学习窗口 > 模型管理配置窗口 > 兜底窗口`。但是，只有模型管理配置窗口大于 0 时才进入比例压缩分支；否则改按 USER 消息数达到 25 判断。

“上次压缩后估算”保存在 `AgentXRunContext` 中，只在当前轮次内有效，不跨轮持久化。无窗口的轮次触发分支不检查 `minNewTokens`。

### 2.2 空闲手动压缩

入口：`POST /api/agentx/chat/compress`，请求体为 `{"sessionId":"..."}`。

手动压缩不要求达到 72%，但必须满足：

- 压缩总开关已开启；
- 当前会话没有运行中的回合；
- 当前会话没有等待审批或等待恢复的挂起回合；
- 部署已启用 JDBC 分布式状态库；
- AgentState 上下文非空，且消息数大于 `manualKeepMessages`，默认至少 7 条。

手动压缩默认保留尾部 6 条。实现先读取带版本的 AgentState，生成压缩结果后通过 `saveIfVersion` 做 CAS 写回；只有写回成功，才写摘要消息行和广播事件，避免 UI 分割线与模型真实上下文不一致。

### 2.3 上下文超限自愈

模型调用失败后，只有同时满足以下条件才进入自愈：

- HTTP 状态码为 400、413、422，或异常没有状态码；
- 异常链消息命中上下文超限关键词，例如 `context length`、`too many tokens`、`上下文长度`；
- 当前轮次尚未使用过超限自愈名额。

处理步骤：

1. 优先从服务端报错中解析真实窗口；解析不到时，取被拒请求校准估算的 80%；再取不到则取当前有效窗口的 80%。
2. 学习窗口夹在 1024～4,000,000，并写回会话。
3. 强制压缩，保留尾部 2～4 条，取 `manualKeepMessages` 与 4 的较小值，且不少于 2 条。
4. 使用压缩后的上下文重试模型一次；再次失败或没有可压缩历史时，保留原始超限错误。

### 2.4 跳过压缩的场景

- 子代理会话：避免子代理压缩父会话上下文或写入父会话压缩记录。
- 审批、等待等恢复回合：避免恢复输入与压缩交错。
- 对话太短、未达到触发条件、估算失败或窗口读取失败：按原上下文继续。
- 非上下文超限错误：不做超限自愈。

## 3. Token 计量与校准

### 3.1 本地估算

`AgentXMeasuredModel` 在 `Model.stream` 真正发送请求前采样最终 messages 和 tools。估算内容包括：

- system 提示词；
- 工具名称、描述、输入参数和输出 schema；
- system 中的 `## Available Skills` 技能段；
- 普通消息、思考文本、工具调用参数和工具结果。

文本使用字符启发式，不是 BPE 分词：

```text
token 估算 = ceil(汉字数 × 1.5 + 其他非空白字符数 / 4)
```

图片、音视频等无法按文本估算，真实调用后的差额会计入展示分项 `other`。

### 3.2 真实用量校准

框架 `ModelCallEndEvent.usage` 提供真实 `prompt_tokens` 和 `completion_tokens`。事件桥用真实输入 token 校准会话系数：

```text
observed = clamp(真实 prompt_tokens / 本地全量估算, 1.0, 3.0)
next = previous == null ? observed : previous × 0.5 + observed × 0.5
next = 保留三位小数
```

真实输入不超过 500 token 时不校准；平滑后的相对变化小于 2% 时不写库。校准系数保存在 `agentx_session.context_calibration`，用于后续自动压缩判断。

### 3.3 窗口学习

- 成功调用的 `prompt_tokens + completion_tokens` 超过当前有效窗口时，说明窗口配置偏小，学习值上调到实际用量。
- 真实超限时按第 2.3 节下调。
- 学习值保存在 `agentx_session.learned_context_window`，范围为 1024～4,000,000。
- 切换会话模型时清空学习窗口，但保留估算校准系数。

模型调用成功后发布 `context_usage`，优先展示真实 usage；没有 usage 时展示本地估算。校准和学习值写库后，当前 run 已持有的 session 快照不一定立即刷新。

## 4. 摘要生成与上下文替换

`AgentXCompactionService` 将首个 system 消息从待压缩对话中剥离，其余消息交给 `ConversationCompactor`。system 不参与摘要，压缩完成后再拼回请求开头。

框架压缩配置为：

- `triggerMessages=1`：触发决策已经由项目中间件完成；
- `keepMessages`：按路径传入 12、6 或 2～4；
- `keepTokens=0`；
- `flushBeforeCompact=false`、`offloadBeforeCompact=false`；
- 不启用额外 prune。

框架返回“摘要消息 + 安全切点后的尾部消息”。安全切点可能调整实际保留尾部，因此项目按框架返回的尾部反推压缩区间，而不是简单按配置条数截断。

摘要提示词要求严格输出四段，没有内容写“无”：

1. `## 会话目标`
2. `## 已确认信息与结论`
3. `## 已完成的动作与产出`
4. `## 待办与下一步`

摘要默认复用会话模型。`rule.agentx.compaction.summary-model` 可覆盖模型，但当前实现把配置值整体作为 `modelId`，provider 仍使用会话的 `providerId`；并没有按配置注释中的 `providerId:model` 拆分。管理台目前没有该配置项。

摘要调用经过计费包装，来源记为 `COMPRESS`，只记账不预占配额，避免预算耗尽后无法压缩。它没有经过 `AgentXRetryingModel`，没有压缩专用重试；手动压缩最多阻塞到 `sse-timeout-ms`，默认 30 分钟。

## 5. 状态、持久化与一致性

### 5.1 模型上下文与 UI 投影

两者职责不同：

| 数据 | 用途 |
|---|---|
| AgentScope AgentState | 模型上下文的唯一事实来源，保存摘要和保留尾部 |
| `agentx_message` | 前端消息和摘要分割线的 UI 投影，不反向重建模型上下文 |
| `agentx_session` | 保存校准系数和学习窗口 |
| `agentx_turn` | 汇总真实输入/输出 token |
| `agentx_event` | 保存可重放事件；`context_compressed` 不在持久化集合中 |

自动压缩直接更新当前 AgentState 和本次 ReasoningInput。手动压缩先 CAS 写回持久化 AgentState，再写 UI 投影。

### 5.2 摘要消息与压缩边界

每次压缩会追加一条 `agentx_message`：

- `role=system`；
- `kind=summary`；
- `content` 为摘要正文；
- `compressed=false`，不作为普通聊天气泡渲染。

`blocks_json` 保存：

- `type=summary`；
- `trigger=auto/manual/overflow`；
- 自动压缩时的 `iteration`；
- `lastCompressedId`；
- `compressedCount`；
- `historyTokensBefore/historyTokensAfter`；
- `contextAfter`；
- `contextWindow`。

随后把数据库 id 不大于 `lastCompressedId` 的普通消息投影标记为 `compressed=true`。这里的 token 数是**被压缩历史消息与摘要的估算差值**，不是完整请求用量；手动压缩计算 `contextAfter` 时未传 tools，因此该值不包含工具 schema。

### 5.3 失败语义

- 自动摘要失败：记录告警，继续使用原上下文推理。
- 超限自愈摘要失败：保留原始模型错误，不进行无效重试。
- 手动 CAS 被否决：不写摘要投影，也不广播压缩事件。
- AgentState 写回、摘要落库或事件广播失败：当前实现主要记录告警，不回滚已经完成的压缩；自动路径的 AgentState 内存写回失败也只告警。
- `context_compressed` 只实时广播；刷新后依赖已落库的摘要行恢复展示。

## 6. 前端表现

- 上下文计量条显示真实用量或本地估算，并区分 system、tools、Skill、messages、other。
- 会话空闲且当前占用达到 50% 时，计量条提示中显示“压缩上下文”按钮；50% 只是按钮展示条件，不是自动压缩阈值。
- 手动压缩期间显示“压缩中...”；后端仍会再次校验运行、挂起和分布式状态库条件。
- 压缩边界显示“已压缩上下文”分割线，展示压缩条数和历史 token 前后变化；超限压缩额外显示徽标。
- 点击分割线展开摘要正文；默认不展开。
- 边界之前的消息置灰，但仍保留在 UI 投影中。
- 实时事件和手动接口响应都会更新消息顺序与上下文计量。
- 刷新时从快照读取摘要行和 `compressed` 标记，按 `lastCompressedId` 将摘要重新插回压缩边界。默认快照只取最近 60 条消息，较早且已不在快照范围内的边界可能无法完整还原。

## 7. 配置项

当前仓库配置未显式覆盖压缩参数，实际使用 `AgentXProperties.Compaction` 的默认值。可按需在 `application.yml` 或等价配置来源设置：

```yaml
rule:
  agentx:
    compaction:
      enabled: true
      ratio: 0.72
      turn-threshold: 25
      keep-messages: 12
      manual-keep-messages: 6
      min-messages: 6
      min-new-tokens: 10000
      fallback-window: 128000
      summary-model: ""
```

比例不在 `(0,1)` 或不是有限值时回退到 0.72；条数类配置在服务中按最小可用值收敛。

## 8. 测试覆盖

当前压缩相关自动化测试位于 `service-runner/src/test/java/cn/xjbpm/rule/agentx/compaction/`：

- `AgentXCompactionServiceTest`：17 个用例，覆盖摘要与边界落库、CAS 否决、校准系数、配置/学习窗口、窗口上下调、非法比例、摘要模型覆盖和压缩计费。
- `AgentXCompactionMiddlewareTest`：14 个用例，覆盖恢复/子代理跳过、消息门槛、比例与轮次触发、新增量门槛、失败降级、超限压缩重试和每轮仅一次自愈。
- `AgentXContextOverflowTest`：7 个用例，覆盖状态码、关键词、服务端窗口解析。

这些测试以 mock 或脚本化模型为主，不等于真实模型和真实数据库端到端验证。当前未见的专门覆盖包括：手动 API + CAS + 真实 AgentState 全链路、校准 EMA 与 2% 写库阈值、框架工具安全切点、前端分割线展示。

### 本次执行结果

2026-11-26 使用 JDK 21.0.1、Maven 3.9.16 执行：

```bash
mvn -pl service-runner -am \
  -Dtest=AgentXCompactionServiceTest,AgentXCompactionMiddlewareTest,AgentXContextOverflowTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

结果：`BUILD SUCCESS`，合计 38 个用例，Failures 0、Errors 0、Skipped 0。该结果只证明当前自动化测试通过，不代表真实模型调用或前端交互已经实测。

## 9. 关键源码索引

| 职责 | 文件 |
|---|---|
| 中间件注册、禁用框架自动压缩 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/kernel/HarnessAgentFactory.java:140` |
| 自动触发、跳过、超限自愈 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/compaction/AgentXCompactionMiddleware.java:64` |
| 窗口、校准、摘要执行与投影 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/compaction/AgentXCompactionService.java:115` |
| 超限识别与窗口解析 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/compaction/AgentXContextOverflow.java:75` |
| 默认配置 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/config/AgentXProperties.java:163` |
| 空闲手动压缩与 CAS | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/chat/AgentXChatService.java:355` |
| 请求前分项采样 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/kernel/AgentXMeasuredModel.java:48` |
| 本地 token 估算 | `../engine/src/main/java/cn/xjbpm/rule/common/utils/TokenEstimator.java:30` |
| usage 校准与窗口学习 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/stream/AgentXEventBridge.java:215` |
| 会话校准写库 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/session/AgentXSessionService.java:214` |
| 摘要行与压缩标记 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/session/AgentXMessageService.java:73` |
| 快照恢复摘要和压缩标记 | `../service-agent/src/main/java/cn/xjbpm/rule/agentx/session/AgentXSnapshotService.java:58` |
| 前端重排与实时更新 | `../../rule-engine-web/src/pages/AgentX/store/taskStore.ts:1686` |
| 压缩分割线 | `../../rule-engine-web/src/pages/AgentX/components/blocks/CompactedDivider.tsx:11` |
| 上下文计量与手动按钮 | `../../rule-engine-web/src/pages/AgentX/components/ContextMeter.tsx:60` |

> 注意：前端源码不在 `rule-engine` 仓库内，上表前端路径以工作区根目录 `D:\WorkSpace\xj-rule-engine` 为基准。
