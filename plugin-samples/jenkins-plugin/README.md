# Jenkins 构建插件

通过对话查询 Jenkins 的 Job、构建、队列、节点与测试报告，拉取控制台日志做分段检索；在实例级开关允许时可触发构建。一个插件可管理多个 Jenkins 实例。

## 能力

| action | 说明 |
|---|---|
| `jobs` | 根目录 / 文件夹（`folder`）/ 视图（`view`）下的 Job 列表，支持 `keyword` |
| `job_detail` | Job 详情、健康度、最近构建、构建参数定义；Git Parameter 会动态拉取分支/标签列表 |
| `builds` | 最近构建列表 |
| `build_detail` | 结果、时长、触发人、参数、变更集、Pipeline 阶段 |
| `console` | 控制台日志落盘为临时文件，返回 `logId` + 尾部摘要 |
| `log_search` / `log_page` | 按 `logId` 检索关键字 / 翻页 |
| `queue` | 队列项状态（WAITING/BLOCKED/STARTED/CANCELLED）或按 Job 列出排队项 |
| `nodes` | 代理节点在线状态、执行器、标签 |
| `test_report` | JUnit 汇总与失败用例 |
| `trigger`（独立工具） | 触发无参 / 参数化构建，返回 `queueId` |

控制台日志不会整段塞进工具结果：`console` 只给尾部预览 + `logId`，必须用 `log_search` / `log_page` 继续读。日志文件默认在 `${java.io.tmpdir}/xj-jenkins-logs`，按 12 小时 / 200MB 自动清理。

### Git Parameter 分支列表

`job_detail` 识别 `GitParameterDefinition`（Git Parameter 插件）与 `ListGitBranchesParameterDefinition`（List Git Branches 插件）。这两个插件的候选值不在参数定义里，插件会额外请求 Job 级接口动态获取：

```
/job/<路径>/descriptorByName/<参数类名>/fillValueItems?param=<参数名>
```

结果为 JSON 时读取 `values[].value`；旧版本返回 HTML `<option>` 时也会解析。输出字段：

- `dynamic: true`、`gitKind`：`branch` / `tag` / `branchOrTag` / `revision` / `pullRequest`
- `choices`：分支/标签值（最多 200 个；超过时附 `choicesTotal` 与 `choicesTruncated`）
- `choicesError`：拉取失败原因（插件未安装返回 404、SCM 凭据不可读、反向代理等），此时 `defaultValue` 仍会返回，Job 详情不会整体失败

每个 Job 最多动态拉取 5 个 Git 参数，避免分支很多时拖慢 `job_detail`。触发时直接传 `choices` 里的值即可；Git 参数值会出现在 `unvalidatedParameters`（插件不做取值校验，由用户按列表确认）。

## 配置

在「插件管理 > 配置」中以表格形式维护实例，每个实例一行：

| 列 | 说明 |
|---|---|
| 名称 | 工具参数 `instance` 使用的名称；字母、数字、`_`、`-`，1–32 位，区分大小写 |
| 用户名 | Jenkins 用户名，与 API Token 组成 Basic Auth |
| 地址 | Jenkins 根地址，必须 http(s)；若粘贴的是 Job 链接（含 `/job/` 或 `/view/`），会自动截断到该段之前 |
| API Token | Jenkins 用户设置里生成的 **API Token**，不是登录密码 |
| 允许触发构建 | 只有开启的实例才允许 `plugin_jenkins_trigger`，默认关闭 |

- 最多 10 个实例；名称重复、地址非法会直接拒绝保存。
- API Token 加密保存且不回显（显示「已配置」标记）。按行保存：
  - 修改地址、用户名、开关或名称时，留空的 Token 保持原值；改名不会丢失 Token。
  - 删除整行才会删除对应 Token。
- 输入新 Token 时输入框是可见的（平台暂无掩码文本域），请在可信环境操作。
- 行内必填项缺失时，配置面板顶部会提示（例如 `instances[prod].token`）；补全并保存后工具才可执行。

> 1.1.0 起实例配置由「两段文本」升级为表格。旧文本配置不再读取，旧值会在下次保存时清理，升级后请按表格重新添加一次实例（Token 需重新输入）。

### 其他

- `defaultInstance`：省略 `instance` 参数时使用，必须与表格中的名称一致；只有一个实例时可留空。
- `insecureSkipTlsVerify`：仅在自签名证书环境开启，默认关闭。
- `requestTimeoutSeconds`：单请求超时，默认 10 秒；单次调用总预算 20 秒。
- `inlineLogLines` / `fetchLogLines`：内联行数 / 落盘保留行数。
- `logStoreDir`：日志目录，默认系统临时目录下的 `xj-jenkins-logs`。
- `maxBuilds`：`builds` 默认返回条数。

## 触发构建

调用顺序：

1. `plugin_jenkins_query action=job_detail` 核对 Job 与参数定义。
2. 向用户说明实例、Job、参数，取得当前对话的明确同意。
3. `plugin_jenkins_trigger` 传 `job`、可选 `parameters`（`[{name, value}]`）与 `confirm=true`。
4. 返回 `queueId` 后，用 `query action=queue queueId=...` 核对；进入构建后返回的 `buildNumber` 即构建号（`wait_for` 的条件路径写 `$.buildNumber`，不是 `$.executable.number`）。不要立即重复触发。

门禁与校验：

- 实例第四列为 `false` 时直接拒绝，**不发任何网络请求**。
- 缺少 `confirm=true` 时拒绝。
- Job 已在队列（`inQueue=true`）或不可构建（文件夹/多分支父节点）时拒绝。
- 未知参数、choice 越界、布尔值非法都会拒绝并列出可用值。
- 未提供的参数补 Jenkins 默认值后显式提交；`password` / `file` / `credentials` / `run` / `patch` 类参数不允许经对话传入，提交时省略并由 Jenkins 使用默认值（结果里的 `omittedSensitiveParameters` 会列出）。
- 触发成功返回 `queueId`、实际提交的 `parametersUsed`；未知类型参数会列在 `unvalidatedParameters`。

> AUTO 审批模式下，平台不会逐次人工审批，`allowTrigger` 是唯一硬门禁。生产实例建议保持 `false`，只在测试实例开启。

## 常见问题

- **401**：用户名或 API Token 错误/过期。Token 不是登录密码。
- **302 跳登录页**：认证失败或反向代理要求额外登录。
- **403（GET）**：缺少 Overall/Read 或 Job/Read；文件夹需要逐级授权。
- **403（触发）**：缺少 Job/Build 权限；或 CSRF crumb 与 `JSESSIONID` 未成对送达。插件会自动获取 crumb 并在失败时重取一次，若仍失败，检查反向代理是否剥离 `Set-Cookie`、是否改写 context path（`X-Forwarded-*`）。
- **404**：资源不存在，或当前用户无读权限（Jenkins 对无权限资源也返回 404）。
- **HTML 页面报错**：通常是登录页或代理错误页，插件只回传 `<title>`，不会把 HTML 塞给模型。
- **Git Parameter 没有分支列表**：看 `job_detail` 里的 `choicesError`。404 多为 Git Parameter 插件未安装或版本过旧；其他错误通常是 SCM 凭据不可读或反向代理拦截。此时仍可用 `defaultValue` 或手工传分支名触发。
- **自签名证书**：开启 `insecureSkipTlsVerify`；否则报 TLS 错误。

## 本次未实现

abort / replay / 取消排队、文件或补丁参数上传、BlueOcean、Allure、多分支扫描、RSS 轮询、收藏/通知。参数级 `serverUrl` 覆盖也不支持——实例只能按名称选择，避免 SSRF 与共用 Token 风险。

## 本地编译与测试

需要 JDK 21（默认 JAVA_HOME 是 17 会编译失败）：

```bash
JAVA_HOME="/c/Program Files/Java/openjdk-21.0.1"
cd D:/WorkSpace/xj-rule-engine/rule-engine/plugin-samples/jenkins-plugin
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/jenkins/*.java \
  src/test/java/cn/xjbpm/rule/plugin/jenkins/JenkinsMockServerTest.java
"$JAVA_HOME/bin/java" -cp target/test-classes cn.xjbpm.rule.plugin.jenkins.JenkinsMockServerTest
```

`JenkinsMockServerTest` 用两个本地 `HttpServer` 模拟双实例，覆盖 Basic 认证、crumb + cookie、文件夹路径、201 + Location、队列、渐进式日志、302/401/403/404/HTML、路径穿越拒绝、Token 脱敏、参数校验、Git Parameter 动态分支（JSON / HTML 回退 / 失败降级 / 空默认值不覆盖）、`allowTrigger=false` 零请求与跨实例 Token 隔离，共 129 项断言。

## 打包

```bash
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -d target/packager \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
"$JAVA_HOME/bin/java" -cp target/packager cn.xjbpm.rule.plugin.build.PluginPackager .
```

产物 `jenkins.zip` 只包含 `plugin.json`、`tools/`、`src/main/java/`（排除 `api/PluginTool.java`）与 `test-cases/`。平台插件管理上传同名包即为更新，已配置的实例与 Token 会保留。
