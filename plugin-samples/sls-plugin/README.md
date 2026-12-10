# 阿里云日志服务（SLS）插件

通过对话浏览阿里云 SLS 的 Project 与 Logstore、按时间范围与查询语句检索日志、查看时间分布，并复用控制台已保存的查询（Saved Search）。一个插件可管理多个「账号 + 地域」实例，`project` 作为参数传入。

**只读插件**：不写日志、不改 Logstore / 索引 / 采集配置，也不做告警。

## 能力

| action | 说明 |
|---|---|
| `projects` | 当前账号在该地域可见的 Project 列表，支持 `keyword` |
| `logstores` | Project 下的 Logstore 列表，支持 `keyword` 与 `offset` / `limit` |
| `logstore_detail` | Logstore 详情（TTL、Shard 数、创建/修改时间、自动分裂等） |
| `search` | 按时间范围 + 查询语句检索日志；支持 SQL 分析语句 |
| `histogram` | 时间分布直方图（返回每个区间的 `count` 与 `progress`） |
| `saved_searches` | 控制台保存的查询列表 |
| `run_saved_search` | 按名称取出保存的查询并执行 |
| `log_search` / `log_page` | 对 `search` 落盘的结果按关键字检索 / 翻页，**无网络请求** |

日志不会整段塞进工具结果：`search` 命中行数超过 `inlineMaxLines`（默认 50）或序列化后超过 `inlineMaxChars`（默认 20000 字符）时，结果落盘并返回 `logId` + 前 5 行预览，必须再用 `log_search` / `log_page` 读取。落盘目录默认 `${java.io.tmpdir}/xj-sls-logs`，按 12 小时 / 200MB 自动清理。

## 配置

在「插件管理 > 配置」中以表格形式维护实例，每个实例一行 = 一个账号在一个地域：

| 列 | 说明 |
|---|---|
| 名称 | 工具参数 `instance` 使用的名称；字母、数字、`_`、`-`，1–32 位 |
| 地域 Endpoint | 只要 host，如 `cn-hangzhou.log.aliyuncs.com`；不要带 `https://`，也不要带 project 前缀 |
| AccessKey ID | RAM 用户的 AccessKey ID |
| AccessKey Secret | 对应的 Secret，加密保存且不回显 |

- 最多 10 个实例；名称重复、Endpoint 非法会直接拒绝保存。
- Endpoint 必须是 `*.aliyuncs.com` 的裸域名，不能带端口、路径、`?`、`#` 或空白。
- 修改名称/Endpoint/AK 时留空 Secret 保持原值；删除整行才会删除对应 Secret。

### 其他配置

- `defaultInstance`：省略 `instance` 参数时使用，必须与表格中的名称一致；只有一个实例时可留空。
- `requestTimeoutSeconds`：单请求超时，默认 10 秒（3–20）；单次调用总预算 20 秒。
- `maxRangeHours`：单次查询允许的最大时间跨度，默认 24 小时（1–168）。
- `inlineMaxLines` / `inlineMaxChars`：内联返回的行数上限 / 字符上限，超过即落盘。
- `logStoreDir`：日志落盘目录，默认系统临时目录下的 `xj-sls-logs`。
- `allowTestEndpoint`：仅供本地 mock 测试，允许 `http://127.0.0.1:port`；生产保持关闭。
- `debug`：默认关闭。开启后每次请求把 `method`、URL、待签串与签名写到 worker stderr（不含 AK/SK），只用于排查 401。

## 时间与查询语义

`from` / `to` 支持三种写法：

- 相对：`15m`、`1h`、`24h`、`7d`（`数字 + s/m/h/d`）。
- 绝对：10 位 epoch 秒、13 位 epoch 毫秒（自动换算）、ISO-8601（必须带时区，如 `2026-10-27T08:00:00Z`）。
- 省略时 `to=now`、`from=to-15m`。

区间为左闭右开 `[from, to)`。以下情况在发请求前就拒绝：格式错误、`from >= to`、跨度超过 `maxRangeHours`、`to` 超过当前时间 5 分钟。

查询语句：

- `*` 表示全部日志；`level: ERROR and not status: 200` 为检索语句。
- 以 `|` 开头的部分为 SQL 分析，例如 `* | SELECT status, count(*) AS pv GROUP BY status ORDER BY pv DESC LIMIT 20`。
- **SQL 查询下 SLS 会忽略 `line` / `offset`**，工具只取一页并返回 `paginationHint`；分页请写在 SQL 的 `LIMIT` 里。
- 检索语句每次最多取 100 行、最多翻 5 页（即 `limit` ≤ 500）；`offset` 上限 10000。
- `meta.count` 是**本次返回条数**（服务端按 `line` 封顶），不是匹配总数，因此结果里不提供 `matchedCount`；跨页是否还有更多用 `mayHaveMore`（结果为真表示恰好达到 `limit`，可能还有）。
- 响应压缩看 `x-log-compresstype`（gzip/deflate 解压，lz4/zstd 直接报错），同时兼容反向代理改写的 `Content-Encoding`。
- 未开启索引的 Logstore 无法检索，会返回 `IndexConfigNotExist`。

## 结果处理

- 行数或字符数在阈值内：`logs` 直接内联。
- 超过阈值：返回 `logId`、`logFile`、`totalLines`、`bytes`、`preview`（前 5 行）与 `next` 提示；行内 `__time__` 会额外补 `__timeIso`（ISO-8601 UTC）。
- `log_page`：`startLine` 从 1 开始，单次最多 500 行 / 16000 字符；返回 `eof`、`nextStartLine`、`charTruncated`、`totalLines`。
- `log_search`：不区分大小写，`contextLines` 0–3，`maxMatches` 1–50；返回 `matches[{lineNumber,line,context[]}]`、`totalMatches`。
- `progress` 原样返回，`complete=false`（Incomplete）不视为失败，只是结果可能不完整。

## 签名实现

按 SLS Signature V1 自行实现（JDK 的 `javax.crypto.Mac`，不依赖阿里云 SDK），并与官方 `aliyun-log-python-sdk` 的 `AuthV1` 逐请求比对通过：

- `StringToSign = VERB\nContent-MD5\nContent-Type\nDate\nCanonicalizedLOGHeaders\nCanonicalizedResource`
- `Content-MD5` 用**大写十六进制**；GET 不带该头，待签串中为空行
- `CanonicalizedLOGHeaders` 取 `x-log-*` / `x-acs-*`，小写、按名排序；`x-log-date` 与 `Date` 同值发出但**不参与签名**（官方 SDK 行为，规避拦截 `Date` 的代理）
- `CanonicalizedResource` 的 query **按 key 排序后使用原始值**（空格、`*`、中文都不编码）；只有真正发出去的 URL 才做百分号编码。这一点写错会导致带查询参数的请求（如 `histogram`）返回 401

## 常见问题

- **401 有两种，看错误文本区分**：
  - `SignatureNotMatch`（签名不匹配）：1) AK/SK 是否同一账号、未被禁用，粘贴时不带首尾空格；2) 本机时间与标准时间偏差是否超过 15 分钟（错误信息里会指出偏差秒数）；3) 是否用了 STS 临时凭证（不支持）；4) 中间是否有改写/删除请求头的代理。仍无法定位时打开配置项 `debug`，重试后在服务日志里检索 `[sls] sign`，可以直接看到实际待签串与签名。
  - `签名已通过，但 RAM 拒绝了这个 AK`（SLS 返回 `errorCode=Unauthorized`、`errorMessage=denied by sts or ram`）：AK 本身有效，是策略不足。错误信息会带缺失的 `AuthAction` 与 RAM 主体 ARN 尾部；到 RAM 控制台给该用户授予 `AliyunLogReadOnlyAccess`（日志服务只读系统策略）即可，或按提示 action 逐项放行。
- **403**：RAM 权限不足。只读查询至少需要 `log:ListProject`、`log:GetLogStore`、`log:GetLogStoreLogs`、`log:GetHistograms`、`log:ListSavedSearch`。
- **404 ProjectNotExist / LogStoreNotExist**：资源名写错，或当前账号没有该资源的读权限（SLS 对无权限资源也可能返回 404）。
- **400 InvalidQueryString**：查询语法错误；**InvalidTimeRange**：时间区间非法；**IndexConfigNotExist**：该 Logstore 未开启索引，无法检索。
- **HTML 错误页**：通常是网关或代理错误，插件只回传 `<title>`。
- **报错里出现 `***`**：插件会把 AccessKey ID / Secret 与 `Authorization` 头全部脱敏，属正常现象。

## 本地编译与测试

需要 JDK 21（默认 JAVA_HOME 是 17 会编译失败）：

```bash
JAVA_HOME="/c/Program Files/Java/openjdk-21.0.1"
cd D:/WorkSpace/xj-rule-engine/rule-engine/plugin-samples/sls-plugin
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/sls/QueryTool.java \
  src/test/java/cn/xjbpm/rule/plugin/sls/SlsMockServerTest.java
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes cn.xjbpm.rule.plugin.sls.SlsMockServerTest
```

`SlsMockServerTest` 启动两个本地 `HttpServer` 模拟双实例，测试内独立实现一份 Signature V1 参考签名器，逐请求重算签名（不匹配返回 401 `SignatureNotMatch`），以此验证插件签名而非自证。覆盖：GET 不带 Content-MD5 / POST 使用大写十六进制 MD5、x-log 头排序、待签串用原始 query 值而 URL 用编码值、`x-log-date` 不参与签名、Project / Logstore 列表与详情、gzip 响应与分页、大结果落盘与 `log_page` / `log_search` 边界、直方图 Incomplete、Saved Search 解析与执行、400/401/403/404/HTML/lz4 错误映射与脱敏、跨实例凭据隔离、参数与配置校验零请求，共 124 项断言。

真实账号联调时用 `SlsLiveProbe`（不在打包范围内），密钥只从本地文件读取：

```bash
# live.properties 内容：endpoint / accessKeyId / accessKeySecret，可选 project / logstore / query / from / topic
"$JAVA_HOME/bin/java" -cp target/test-classes cn.xjbpm.rule.plugin.sls.SlsLiveProbe live.properties
```

它会依次执行 `projects`（→ `logstores` → `search` → `histogram`），并把签名诊断写到 stderr。不要把这些密钥写进对话或提交到仓库。

## 打包

```bash
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -d target/packager \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
"$JAVA_HOME/bin/java" -cp target/packager cn.xjbpm.rule.plugin.build.PluginPackager .
```

产物 `sls.zip` 只包含 `plugin.json`、`tools/`、`src/main/java/`（排除 `api/PluginTool.java`）与 `test-cases/`。平台插件管理上传同名包即为更新，已配置的实例与 AK/Secret 会保留。

## 本次未实现

写入日志、修改 Logstore / 索引 / 采集配置、删除数据、告警配置、STS 临时凭证、自定义 CNAME 网关、lz4 / zstd 响应解码、实时 tail、上下文查询。
