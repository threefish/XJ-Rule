# FTP / FTPS 文件服务插件

用标准 FTP 协议访问文件服务器：浏览目录、查看元数据、读取文本、下载任意文件（自动登记为会话附件），以及上传文本、创建目录、重命名 / 移动、删除。支持明文 FTP、显式 FTPS（`AUTH TLS`）与隐式 FTPS。

一个插件可配置多个服务器实例，调用时用 `instance` 参数选择。**默认只读**：写入必须先在实例上打开 `allowWrite`，并在调用时传 `confirm=true`。

- 只依赖 JDK：自行实现控制连接、被动模式数据连接（EPSV/PASV）、MLSD/LIST、REST、STOR/RETR、RNFR/RNTO 与 TLS 升级，不引入 Commons Net 等第三方依赖。
- 密码只从插件配置读取，加密保存、不回显，任何错误与日志都会脱敏（`PASS ***`）。
- 不会把完整文件内联进对话：文本按 `maxGetBytes` 分段返回，二进制写入插件产出目录并登记为附件（单文件上限 50MB）。

## 能力

| action | 读/写 | 说明 |
|---|---|---|
| `list` | 读 | 优先 `MLSD`（机器可读，含大小/时间/类型），服务器不支持时回退 `LIST`（解析 Unix / DOS 两种格式）；默认每条只含 `name/isDirectory/size/lastModified`，`detail=true` 再加 `path`；`maxEntries` 默认 100（≤500），大目录用 `offset` 翻页 |
| `stat` | 读 | 依次尝试 `MLST` → `SIZE`（文件）→ `CWD`（目录），返回名称、是否目录、大小、最后修改时间 |
| `get` | 读 | 文本用 `REST` 从 `offset` 读 `length` 字节（默认 64KB，未读完给 `nextOffset`）；二进制/`attach=true` 下载到插件产出目录 |
| `put` | 写 | `STOR` 上传 UTF-8 文本（默认上限 256KB），可指定 `contentType` |
| `mkdir` | 写 | `MKD` 创建目录，父目录必须已存在 |
| `move` | 写 | `RNFR` + `RNTO`；单条用 `path`/`destPath`，批量用 `items`（≤50 条）；`dryRun=true` 只校验并返回映射、**不连接服务器**；`overwrite` 默认 `false` |
| `delete` | 写 | 单个 `path` 或最多 20 个 `paths`；只能删文件（目录返回 550）；`dryRun=true` 只返回计划、**不连接服务器** |

返回的所有 `path` 都相对于实例配置的根目录（含 `basePath`），可以直接作为下一次调用的 `path`。

**目录分页**：`list` 返回 `total` / `offset` / `count` / `hasMore` / `nextOffset`。`hasMore=true` 时用 `offset=nextOffset` 取下一页，直到 `hasMore=false`。默认紧凑字段让上百条目录也只需一次调用。

**批量改名**：`move` 的 `items` 一次提交最多 50 条 `{path, destPath}`，先 `dryRun=true` 预览映射，确认后 `confirm=true` 执行；结果按条返回 `status`，单条失败不影响其余条目。

## 配置

在「插件管理 > 配置」中以表格维护服务器，每行一个：

| 列 | 说明 |
|---|---|
| 名称 | 工具参数 `instance`；字母、数字、`_`、`-`，1–32 位，不可重复 |
| 主机 | 只写主机名或 IP，不要带协议、路径或端口；端口用下一列 |
| 端口 | 1–65535，默认 21；隐式 FTPS 未填时默认 990 |
| 加密方式 | `none` 明文 / `explicit` 显式 FTPS（先连 21 再 `AUTH TLS`）/ `implicit` 隐式 FTPS（连上即 TLS，通常 990） |
| 用户名 | 留空时使用 `anonymous` 匿名登录 |
| 密码 | 加密保存且不回显；留空表示保持原值；匿名登录时留空即可 |
| 根目录 | 可选，工具里的 `path` 相对于该目录，如 `data/reports` |
| 字符集 | 默认 `UTF-8`；老式中文服务器可填 `GBK`（连接后发送 `OPTS UTF8 ON` 仅对 UTF-8 生效） |
| 允许写入 | 默认关闭。关闭时 `put` / `mkdir` / `move` / `delete` 不建立任何连接 |
| 跳过 TLS 校验 | 默认关闭；仅自签名证书的内网服务开启，开启后无法防御中间人攻击 |

其他配置：

- `defaultInstance`：省略 `instance` 时使用，必须与表格名称一致；只有一个实例时可留空。
- `requestTimeoutSeconds`：单请求超时，默认 10 秒（3–30）；单次调用总预算 20 秒。
- `maxGetBytes`：文本单次读取上限，默认 65536（1024–1048576）。
- `maxPutBytes`：`put` 文本上限，默认 262144（1024–2097152）。
- `maxDownloadBytes`：单文件下载上限，默认 52428800（即 50MB，与平台附件上限一致）。
- `debug`：开启后向 worker stderr 打印命令 / 应答码 / 耗时，**密码统一显示为 `PASS ***`**。

配置有任何一行不合法（名称重复、host 带协议或端口、端口越界、加密方式非法、超过 10 行等），整个插件进入配置错误状态：所有 action 直接报错且**零连接**。

## 连接与兼容

- 控制连接与数据连接都使用**被动模式**：优先 `EPSV`，失败回退 `PASV`。
- 被动数据连接只连**控制连接的对端 IP**，忽略 `PASV` 里通告的地址（防 FTP bounce）。
- `TYPE I` 二进制传输；文本读取按实例 `charset` 解码，下载文件原样保存。
- FTPS 在 `AUTH TLS` 后发送 `PBSZ 0` + `PROT P`，数据通道同样加密；数据通道的 TLS 握手在传输命令之后延迟进行（与主流服务端一致）。
- 默认校验证书与主机名；自签名证书请开启 `insecureSkipTlsVerify` 或导入正确证书。
- 传输完成后发送 `QUIT`，每条连接用完即关，不保持长连接。

## 读语义

**文本文件**（扩展名在 `txt/log/md/json/xml/csv/yml/yaml/ini/conf/properties/html/js/ts/java/py/sql/sh/...` 内，或 `asText=true`）：

1. `MLST` / `SIZE` 取元数据判断大小。
2. `REST {offset}` 后 `RETR`，最多读 `length + 1` 字节以判断是否还有剩余。
3. 结果包含 `text` / `bytes` / `totalSize` / `truncated` / `nextOffset`；服务器不支持 `REST` 时会提示改用 `offset=0` 分段读取或 `attach=true`。

**二进制文件**（或文本传 `attach=true`）：完整下载到宿主注入的插件产出目录，平台自动登记为会话附件：

- 结果包含 `fileName` / `mimeType` / `size` / `downloaded`；
- 超过 `maxDownloadBytes`（默认 50MB）直接拒绝；
- 下载失败会删除半成品文件，不留下空附件。

## 写入门禁

- `put` / `mkdir` / `move` / `delete` 需要实例 `allowWrite=true` **且** 调用参数 `confirm=true`，否则在建立连接前直接拒绝，**零连接**。
- `delete` / `move` 支持 `dryRun=true`：只做参数校验并返回计划，不建立连接（也不需要 `confirm`）；建议先给用户看目标再执行。
- `delete` 只删除文件；目录需要先清空再逐个删除（工具不会递归删除）。
- `move` 的源路径与目标相同、批内源/目标重复、超过 50 条都会整批拒绝，**零连接**。
- `move` 的 `overwrite` 默认 `false`（避免误覆盖）；设 `true` 时不再检查目标是否存在。
- `put` 成功返回写入字节数与服务器应答码，便于确认。

## 安全约定

- 密码只来自插件配置（加密列），**绝不向对话索取，也不回显**。
- 错误消息统一脱敏：服务器回显的密码、用户名/密码组合都不会出现在结果里。
- 默认校验 TLS 证书与主机名；`insecureSkipTlsVerify=true` 仅限自签名内网服务。
- 路径限制在实例根目录之下：拒绝绝对路径、`..` 穿越与含控制字符的路径，避免越权访问。
- 不提供任意 URL 代理下载、不读取服务器本地文件、不支持 `SITE` 等管理命令。

## 本地测试

`FtpMockServerTest` 用真实 socket 实现一个 FTP/FTPS 服务端（USER/PASS、FEAT、EPSV/PASV、MLSD/LIST、MLST/SIZE/MDTM、REST、RETR/STOR、MKD/RNFR/RNTO/DELE、AUTH TLS/PBSZ/PROT P、隐式 TLS、自签名证书），覆盖配置校验、MLSD 与 LIST 回退、目录分页、相对路径、文本分段、二进制落盘、写入门禁（零连接）、写入/覆盖/移动语义、批量 move 的整批校验与单条失败、552 配额、错误映射与密码脱敏、多实例隔离、路径安全、显式与隐式 FTPS 共 **278 项断言**。

需要 JDK 21：

```bash
JAVA_HOME="/c/Program Files/Java/openjdk-21.0.1"
cd rule-engine/plugin-samples/ftp-plugin
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/ftp/FileTool.java \
  src/test/java/cn/xjbpm/rule/plugin/ftp/FtpMockServerTest.java \
  src/test/java/cn/xjbpm/rule/plugin/ftp/FtpLiveProbe.java
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes \
  cn.xjbpm.rule.plugin.ftp.FtpMockServerTest
```

FTPS 测试会用 `keytool` 在 `target/` 下生成自签名证书，首次运行略慢。

打包（生成 `ftp.zip`，不含本地 `api/PluginTool.java`）：

```bash
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -d target/packager \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
"$JAVA_HOME/bin/java" -cp target/packager cn.xjbpm.rule.plugin.build.PluginPackager .
```

## 真实环境验证

方式一：在插件管理页填好实例（密码是加密列），然后执行 `test-cases/file.json` 里的只读用例。

方式二（不经过平台）：把地址与密码写进本地 `ftp-live.properties`，跑联调探针：

```properties
host=ftp.example.com
port=21
security=none
username=alice
password=应用密码
basePath=
charset=UTF-8
samplePath=docs/a.md
insecureSkipTlsVerify=false
debug=false
```

```bash
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes \
  cn.xjbpm.rule.plugin.ftp.FtpLiveProbe ftp-live.properties
# 需要在 __xj_probe/ 下试写并立即删除时再加 --write
```

探针默认只跑 `list → stat → get`，只打印路径 / 大小 / 前若干行文本，不打印任何密码。

**凭据只能写进本地属性文件或插件配置，不要粘贴到对话里。**

## 明确不做

- 不递归删除目录、不支持 `SITE CHMOD` / `SITE UTIME` 等服务器扩展命令。
- 不支持主动模式（PORT/EPRT）、FXP（服务器间直传）、压缩传输（MODE Z）。
- 不做断点续传上传（`APPE` / `REST` + `STOR`），`put` 一律覆盖写。
- 不解析 `.ftp` 之外的协议（SFTP 属于 SSH，不可用本插件）。
- 不内联大于 `maxGetBytes` 的文本；不把密码写入错误与日志。
