# Rancher 运维插件

通过对话查看 Rancher 项目 / Pod 状态、分析多个 Pod 的日志、重新部署工作负载。

## 工具

| 工具 | 说明 |
|---|---|
| `plugin_rancher_query` | 只读查询：`projects`、`pods`、`pod_detail`、`pod_metrics`、`logs`、`log_collect`、`log_search`、`log_page`、`log_line`、`log_export`、`pod_exec`、`file_pull`、`workloads` |
| `plugin_rancher_redeploy` | 写操作：重新部署（滚动重启）工作负载，需配置 `allowRedeploy=true` |

典型链路：

1. `query action=projects` 或直接 `query action=pods keyword=xxx` 定位 Pod。
2. 需要完整关键日志时优先使用任务化采集：
   - `{"action":"log_collect","podName":"ns/pod","startTime":"2026-11-26T10:00:00Z","endTime":"2026-11-26T10:15:00Z"}`。
   - 首次返回 `jobId/logId`；`continue=true` 时用同一 `jobId` 继续调用，直到 `continue=false`，工具只返回进度和覆盖率，不返回日志正文。
   - `log_search logId=... keyword=ERROR` 完整统计命中；`hasMore=true` 时用 `nextAfterLine` 续查，不会因展示预算丢失命中位置。
   - `log_page logId=... startLine=1 lineCount=200` 连续翻页；超长行用 `log_line` 按 `charOffset/nextCharOffset` 读全。
   - `log_export logId=... keywords=["ERROR","订单号"] contextLines=2 fileName="keylogs.txt"` 直接生成完整关键日志附件；也可用 `startLine/endLine` 或 `all=true` 选择；`lineNumbers=false` 可导出无行号原文。
   - 禁止复制分页日志再调用 `write_file` 拼接正文；需要附件时使用 `log_export`。
   - 快速场景仍可用 `logs`，但触顶时只作为摘要入口，完整排查应改用 `log_collect`。
3. 需要把历史订单的完整原始日志组装成 TXT 时，优先从容器文件整文件流式拉取（需开启 `allowExec`）：
   - 先 `{"action":"pod_exec","podName":"ns/pod","command":"ls","path":"/app/logs"}` 或 `find` 定位文件。
   - 再 `{"action":"file_pull","podName":"ns/pod","path":"/app/logs/app.log","timeoutSeconds":120}`，一次 exec 长连接流式写入缓存，返回 `logId`。
   - 最后 `{"action":"log_export","logId":"...","all":true,"lineNumbers":false,"fileName":"order-all.txt"}` 生成单个原文附件。
4. 需要看容器内文件时用 `query action=pod_exec`（需开启 `allowExec`）：
   - `{"action":"pod_exec","podName":"ns/pod","command":"ls","path":"/app"}`
   - `{"action":"pod_exec","podName":"ns/pod","command":"read","path":"/app/config/application.yml","startLine":1,"lineCount":200}`
   - 输出同样落盘为 `logId`，再用 `log_search` / `log_page` 翻页或检索。
5. `query action=pod_metrics podName=...` 看当前 CPU/内存（等价 `kubectl top pod`）。
6. `query action=workloads keyword=xxx` 找到 `workloadId`，确认后调用 `plugin_rancher_redeploy`。
7. `query action=pods` 核对新 Pod（滚动更新需要时间）。

## 配置

| 配置项 | 说明 |
|---|---|
| `serverUrl` | Rancher 地址，如 `https://rancher.example.com`，不要以 `/` 结尾 |
| `token` | Rancher API Token，加密保存、不回显 |
| `defaultProjectId` | 可选，如 `local:p-xxxxx`；Token 看不到 `/v3/projects` 时必填 |
| `insecureSkipTlsVerify` | 默认 `true`，自签名证书环境开启 |
| `requestTimeoutSeconds` | 单请求超时，默认 10 秒 |
| `inlineLogLines` | 摘要里每个 Pod 内联的末尾行数，默认 100 |
| `fetchLogLines` | 旧 `logs` 快速路径每个 Pod 落盘的行数，默认 2000 |
| `logByteLimit` | 单窗口/单 Pod 流式请求字节上限，默认 4MiB，范围 64KiB–16MiB；触顶会记录缺口并尝试缩小窗口 |
| `logStoreDir` | 未注入平台缓存目录时的回退目录，默认 `系统临时目录/xj-rancher-logs`；平台运行时会优先使用按插件/会话隔离的应用缓存目录 |
| `allowRedeploy` | 默认 `false`；开启后 `redeploy` 才能执行 |
| `allowExec` | 默认 `false`；开启后 `pod_exec` / `file_pull` 才能执行 |

建议给插件单独创建项目级 Token：只读排查用只读角色，需要重新部署时再授予目标项目的 update 权限。

## 容器内文件查看（pod_exec）

- 只支持 5 个只读命令：`ls`、`stat`、`read`（按行区间读）、`grep`（固定串 + 行号）、`find`（按文件名，最大深度 3）。
- 参数以 argv 数组直接 execve，**不经过 shell**，因此 `;`、`$()`、反引号都不会被解释；`path` 必须是容器内绝对路径。
- 输出上限 512KB，超过即截断；stdout 落盘后返回 `logId`，可用 `log_search` / `log_page` 继续读。
- 单次执行预算 15 秒，超时返回已收到的部分输出并标记 `timedOut`。
- 需要 `pods/exec` 权限：Rancher 的 **Read-only 项目角色没有**，需 Project Owner/Member 或 Kubernetes `edit`；否则 403。
- 依赖镜像内有 `ls/sed/grep/find/stat`；distroless 镜像会返回 “executable file not found”，此时只能用 `logs` / `pod_detail` / `pod_metrics`。
- 二进制文件不会被写入结果（检测到 NUL 字节即标记 `binary`）。

## 容器文件整文件拉取（file_pull）

- `file_pull` 用一条 WebSocket exec 长连接执行容器内 `cat <绝对路径>`，stdout 直接流式写入插件缓存，不再受 `pod_exec` 的 512KB / 15 秒限制。
- 默认超时 120 秒、上限 200MB；可用 `timeoutSeconds`（5–300）和 `maxBytes`（1MiB–200MiB）覆盖。超时、状态非 Success 或触顶时删除临时文件，不保留可能被当作原文的截断内容。
- 落盘文件不带额外头行，原文与容器内文件逐字节一致；manifest 记录 `kind=file_pull`、`sourcePath`、`sourceSha256` 与 exec 状态。
- 需要 `pods/exec` 权限和镜像内的 `cat`；distroless 镜像无法使用。
- 典型导出：`log_export logId=... all=true lineNumbers=false fileName="order-all.txt"`；超过 45MB 自动分卷。

## 资源指标（pod_metrics）

- 通过 `metrics.k8s.io/v1beta1` 读取，返回每个容器的 CPU（毫核）和内存（字节），以及合计。
- 需要集群安装 metrics-server；未安装时返回 404 提示。指标有 15-60 秒延迟。

## 日志缓存、覆盖率与附件

- 平台注入 `__cacheDir` 后，缓存落在 `<cacheDir>/<pluginKey>/<sessionHash>`；未注入时回退到 `logStoreDir`。缓存按 12 小时 TTL / 200MB 总配额清理，采集任务另有 2 小时最大寿命。
- `logs` / `pod_exec` / `file_pull` 生成 `<logId>.log`、`<logId>.json` 和可懒生成的 `<logId>.idx`；`log_collect` 在 `jobs/<jobId>/` 保存 `request.json`、`checkpoint.json`、`manifest.json`、`shards/`、`captured.log` 和 `captured.idx`。
- `logId/jobId` 是 32 位小写十六进制随机串；所有读取动作都校验格式，任务使用文件锁避免并发续采。
- `capturedFileComplete=true` 只表示已成功接收的数据完整写入缓存；`apiVisibleComplete=true` 只表示 Pod Log API 当前可见的请求范围没有缺口。
- Kubernetes Pod Log API 没有 `endTime` 或字节游标，且 kubelet 会轮转/删除日志；即使 `apiVisibleComplete=true`，`sourceRotationUnknown` 仍为 `true`，不能声称历史绝对全量。
- `state=PARTIAL` 时查看 `gaps`；`BYTE_LIMIT`、`TAIL_LIMIT`、`INCOMPLETE_STREAM`、`BUDGET_EXHAUSTED`、`UNPARSEABLE_TIME` 等缺口都不会伪装成完整结果。Pod 的 UID/创建时间/容器状态变化会终止任务，避免混合重建前后的日志。
- `log_export` 把完整命中行和上下文写入平台 `__artifactDir`，在聊天“资料-产出”中形成附件；单卷不超过 45MB，超限自动分卷。文件头包含来源、请求范围、捕获时间、覆盖率、缺口、轮转未知标记、去重数量和源文件 SHA-256。
- 缓存文件和导出附件都可能包含业务敏感信息；缓存依赖会话隔离、TTL/配额与运行机器文件权限（支持 POSIX 时设置为仅所有者可读写），附件继续遵循平台现有访问控制。

## 权限与限制

- Pod 列表、事件、日志都要求底层 K8s RBAC 权限；项目 Token 无法列集群级 `/api/v1/pods`。
- `pod_exec` / `file_pull` 额外需要 `pods/exec`，`pod_metrics` 需要 `metrics.k8s.io/pods` 的 get 权限。
- Rancher 的项目 Pod/Workload 接口不翻译 `name_like` / `state` 等过滤条件，插件在客户端过滤。
- Workload 聚合列表不接受分页，插件用 `limit=-1` 拉全后截断。
- 平台默认 SELECTIVE 审批：每次 `plugin_*` 调用都需要人工批准；只读排查建议切 AUTO。`allowRedeploy` / `allowExec` 是独立硬门禁，AUTO 下仍生效。
- 日志与 exec 输出可能包含业务敏感信息，插件不做内容脱敏；请用最小权限 Token 与行数上限控制。

## Mock 回归

`RancherMockServerTest` 使用本地 HTTP / WebSocket Mock，无第三方测试依赖，覆盖超过 512KB 的 3,221 行日志、13 个命中、UTF-8 超长行、重复/乱序时间戳、字节触顶、断流、Pod 重建、游标搜索、`file_pull` 流式整文件拉取、无行号原文导出与 45MB 分卷。

```bash
# JDK 21
mvn -q test-compile
# Linux/macOS 用 -cp target/classes:target/test-classes
java -cp "target/classes;target/test-classes" cn.xjbpm.rule.plugin.rancher.RancherMockServerTest
```

## 打包

```bash
# JDK 21
mvn -q -DskipTests package
# 生成 rancher.zip（只含 plugin.json、tools、工具源码、test-cases）
# Linux/macOS 用 -cp target/classes:target/test-classes
java -cp "target/classes;target/test-classes" cn.xjbpm.rule.plugin.build.PluginPackager .
```

上传 `rancher.zip` 到插件管理，配置 `serverUrl` 与 `token` 后即可在测试面板或对话中使用。
