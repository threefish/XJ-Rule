# WebDAV 文件服务插件（Nextcloud / ownCloud / 坚果云 / 群晖）

用标准 WebDAV 协议访问云端文件：浏览目录、查看元数据、读取文本、下载任意文件（自动登记为会话附件），以及上传文本、创建目录、移动、复制、删除。兼容 Nextcloud、ownCloud、坚果云、群晖 WebDAV Server 等标准服务。

一个插件可配置多个服务器实例，调用时用 `instance` 参数选择。**默认只读**：写入必须先在实例上打开 `allowWrite`，并在调用时传 `confirm=true`。

- 只依赖 JDK：`java.net.http.HttpClient`（支持 `PROPFIND`/`MKCOL`/`MOVE`/`COPY` 等非标准方法）与 JDK DOM 解析 XML，不引入任何第三方依赖。
- 密码只从插件配置读取，加密保存、不回显，任何错误与日志都会脱敏。
- 不会把完整文件内联进对话：文本按 `maxGetBytes` 分段返回，二进制写入插件产出目录并登记为附件（单文件上限 50MB）。

## 能力

| action | 读/写 | 说明 |
|---|---|---|
| `list` | 读 | `PROPFIND Depth: 1` 列目录，按路径排序；默认每条只含 `name/isDirectory/size/lastModified`，`detail=true` 再加 `path/contentType/etag`；`maxEntries` 默认 100（≤500），大目录用 `offset` 翻页 |
| `stat` | 读 | `PROPFIND Depth: 0` 返回名称、是否目录、大小、最后修改时间、Content-Type、ETag |
| `get` | 读 | 文本按 `Range` 内联返回（默认 64KB，未读完给 `nextOffset`）；二进制/`attach=true` 下载到插件产出目录 |
| `put` | 写 | 上传 UTF-8 文本（默认上限 256KB），可指定 `contentType`，省略时按扩展名推断 |
| `mkdir` | 写 | `MKCOL` 创建目录，父目录必须已存在 |
| `move` | 写 | `MOVE`，单条用 `path`/`destPath`，批量用 `items`（≤50 条）；`dryRun=true` 只校验并返回映射、零请求；单条 `overwrite` 默认 `true`，批量默认 `false` |
| `copy` | 写 | `COPY`，语义同 `move` |
| `delete` | 写 | 单个 `path` 或最多 20 个 `paths`；`dryRun=true` 只返回计划、零请求 |

返回的所有 `path` 都相对于实例配置的根地址（含 `basePath`），可以直接作为下一次调用的 `path`。

**目录分页**：`list` 返回 `total` / `offset` / `count` / `hasMore` / `nextOffset`。`hasMore=true` 时用 `offset=nextOffset` 取下一页，直到 `hasMore=false`。默认紧凑字段让上百条目录也只需一次调用。

**批量改名**：`move` 的 `items` 一次提交最多 50 条 `{path, destPath}`，先 `dryRun=true` 预览映射，确认后 `confirm=true` 执行；结果按条返回 `status`，单条失败不影响其余条目。

## 配置

在「插件管理 > 配置」中以表格维护服务器，每行一个：

| 列 | 说明 |
|---|---|
| 名称 | 工具参数 `instance`；字母、数字、`_`、`-`，1–32 位，不可重复 |
| 服务器地址 | WebDAV 根地址，含协议与路径，如 `https://cloud.example.com/remote.php/dav/files/alice`；不要带用户名密码、查询参数或末尾斜杠 |
| 用户名 | 留空表示匿名访问（仅公开 WebDAV 服务） |
| 密码 / 应用密码 | 加密保存且不回显；留空表示保持原值；Nextcloud / 坚果云建议使用专用应用密码 |
| 默认目录 | 可选，工具未传 `path` 时使用，相对于服务器地址，如 `Documents/报表` |
| 允许写入 | 默认关闭。关闭时 `put` / `mkdir` / `move` / `copy` / `delete` 不发任何请求 |
| 跳过 TLS 校验 | 默认关闭；仅自签名证书的内网服务开启，开启后无法防御中间人攻击 |

其他配置：

- `defaultInstance`：省略 `instance` 时使用，必须与表格名称一致；只有一个实例时可留空。
- `requestTimeoutSeconds`：单请求超时，默认 10 秒（3–30）；单次调用总预算 20 秒。
- `maxGetBytes`：文本单次读取上限，默认 65536（1024–1048576）。
- `maxPutBytes`：`put` 文本上限，默认 262144（1024–2097152）。
- `maxDownloadBytes`：单文件下载上限，默认 52428800（即 50MB，与平台附件上限一致）。
- `allowHttpEndpoint`：仅内网自建服务需要；开启后用户名密码会以明文传输，生产请使用 HTTPS。
- `debug`：开启后向 worker stderr 打印方法 / 路径 / 状态 / 耗时，**不打印密码或 Authorization**。

配置有任何一行不合法（名称重复、地址带账号密码、缺少协议、超过 10 行等），整个插件进入配置错误状态：所有联网 action 直接报错且**零请求**。

## 读语义

**文本文件**（`Content-Type` 以 `text/` 开头，或含 json/xml/csv/yaml，或扩展名在 `txt/log/md/json/xml/csv/yml/yaml/ini/conf/properties/html/js/ts/java/py/sql/sh/...` 内）：

1. 先 `PROPFIND Depth: 0` 取元数据（大小、类型）。
2. 再发 `Range: bytes={offset}-{offset+length-1}` 读一段，按 UTF-8 解码（自动去掉 BOM）。
3. 结果包含 `text` / `bytes` / `totalSize` / `truncated` / `nextOffset`；未读完时用 `nextOffset` 继续。

**二进制文件**（或文本传 `attach=true`）：完整下载到宿主注入的插件产出目录，平台自动登记为会话附件：

- 结果包含 `fileName` / `mimeType` / `size` / `downloaded`；
- 对话里以附件形式呈现，不把内容塞进上下文；
- 超过 `maxDownloadBytes`（默认 50MB）直接拒绝；
- 服务器忽略 `Range`（返回 200）时提示改用 `offset=0` 分段读取或 `attach=true` 下载完整文件。

遇到 301/302/307/308 不会自动跟随（避免把密码发给另一台主机），会提示把实例 `url` 改成最终地址。

## 写入门禁

- `put` / `mkdir` / `move` / `copy` / `delete` 需要实例 `allowWrite=true` **且** 调用参数 `confirm=true`，否则在建立连接前直接拒绝，**零请求**。
- `delete` / `move` / `copy` 支持 `dryRun=true`：只做参数校验并返回计划，不发出任何请求（也不需要 `confirm`）；建议先给用户看目标再执行。
- `move` / `copy` 的源路径与目标相同、批内源/目标重复、超过 50 条都会整批拒绝，**零请求**。
- `move` / `copy` 的 `overwrite=false` 时目标已存在返回 412，不会误覆盖；批量模式默认不覆盖。
- 写入成功返回 `status` / `etag` / `lastModified`，便于确认版本。

## 安全约定

- 密码只来自插件配置（加密列），**绝不向对话索取，也不回显**。
- 错误消息统一脱敏：服务器回显的密码、`Authorization` 都不会出现在结果里。
- 默认校验 TLS 证书与主机名；`insecureSkipTlsVerify=true` 仅限自签名内网服务。
- `allowHttpEndpoint` 默认关闭；明文 HTTP 只用于本地调试或内网自建服务。
- 路径限制在实例 `url + basePath` 之下：`..` 会被规范化拒绝，避免越权访问其他目录。
- 不提供任意 URL 代理下载、不读取服务器本地文件。

## 本地测试

`WebDavMockServerTest` 会启动本地 `com.sun.net.httpserver.HttpServer`，实现 Basic 认证、`PROPFIND` / `Range` / `PUT` / `MKCOL` / `MOVE` / `COPY` / `DELETE`，覆盖配置校验、目录列举与分页、相对路径、文本分段、二进制落盘、写入门禁（零请求）、批量 move 的整批校验与单条失败、412 覆盖语义、401/404/500 映射与密码脱敏、多实例隔离、路径安全等共 **255 项断言**。

需要 JDK 21：

```bash
JAVA_HOME="/c/Program Files/Java/openjdk-21.0.1"
cd rule-engine/plugin-samples/webdav-plugin
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/webdav/ResourceTool.java \
  src/test/java/cn/xjbpm/rule/plugin/webdav/WebDavMockServerTest.java \
  src/test/java/cn/xjbpm/rule/plugin/webdav/WebDavLiveProbe.java
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes \
  cn.xjbpm.rule.plugin.webdav.WebDavMockServerTest
```

打包（生成 `webdav.zip`，不含本地 `api/PluginTool.java`）：

```bash
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -d target/packager \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
"$JAVA_HOME/bin/java" -cp target/packager cn.xjbpm.rule.plugin.build.PluginPackager .
```

## 真实环境验证

方式一：在插件管理页填好实例（密码是加密列），然后执行 `test-cases/resource.json` 里的只读用例。

方式二（不经过平台）：把地址与密码写进本地 `webdav-live.properties`，跑联调探针：

```properties
url=https://cloud.example.com/remote.php/dav/files/alice
username=alice
password=应用密码
basePath=
samplePath=Documents/报表.txt
allowHttpEndpoint=false
insecureSkipTlsVerify=false
debug=false
```

```bash
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes \
  cn.xjbpm.rule.plugin.webdav.WebDavLiveProbe webdav-live.properties
# 需要在 __xj_probe/ 下试写并立即删除时再加 --write
```

探针默认只跑 `list → stat → get`，只打印路径 / 大小 / 前若干行文本，不打印任何密码。

**凭据只能写进本地属性文件或插件配置，不要粘贴到对话里。**

## 明确不做

- 不解析 `.dav` 之外的协议（SMB / FTP / SFTP 请用各自插件）。
- 不支持跨实例 `move` / `copy`，不支持服务器端批量递归复制。
- 不支持 WebDAV ACL、版本控制（Versioning）、配额查询、锁（LOCK/UNLOCK）。
- 不自动跟随重定向，避免凭据泄露到其他主机。
- 不内联大于 `maxGetBytes` 的文本；不把密码或 Authorization 写入错误与日志。
