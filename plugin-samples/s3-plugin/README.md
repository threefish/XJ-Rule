# S3 对象存储插件（阿里云 OSS / 腾讯云 COS / AWS S3 / 京东云 OSS）

用同一套 **S3 REST + AWS Signature V4** 实现访问四家对象存储：浏览 Bucket、列对象、查看元数据、读取文本、下载文件（自动登记为会话附件）、生成预签名 URL，以及上传文本、复制、删除对象。

一个插件可配置多个「账号 + 地域」实例，调用时用 `instance` 参数选择。**默认只读**：写入必须先在实例上打开 `allowWrite`，并在调用时传 `confirm=true`。

- 只依赖 JDK（`javax.crypto.Mac` 自实现 SigV4、JDK DOM 解析 XML），不引入任何厂商 SDK。
- AccessKey Secret / Session Token 只从插件配置读取，加密保存、不回显，任何错误与日志都会脱敏。
- 不会把完整文件内联进对话：二进制对象返回 `fileUrl`，文本对象按 `maxGetBytes` 分段返回。

## 能力

| action | 读/写 | 说明 |
|---|---|---|
| `buckets` | 读 | 账号可见的 Bucket 列表，支持 `keyword` 与 `limit` |
| `objects` | 读 | 列对象：`prefix` / `delimiter` / `maxKeys`（≤1000）/ `continuationToken` / `startAfter` |
| `stat` | 读 | 对象元数据：大小、ETag、Content-Type、Last-Modified、存储类型、`x-amz-meta-*`、版本号 |
| `get` | 读 | 文本对象按 Range 内联返回（默认 64KB，超出给 `nextOffset`）；二进制对象返回预签名 `fileUrl` |
| `presign` | 读/写 | 生成 GET / PUT 临时 URL；`method=PUT` 属于写操作 |
| `put` | 写 | 上传 UTF-8 文本（默认上限 256KB），可按扩展名推断或指定 `contentType`，支持 `ifAbsent` |
| `copy` | 写 | 同 Bucket 或跨 Bucket 复制，`metadataDirective=COPY/REPLACE` |
| `delete` | 写 | 单个或最多 20 个 Key；`dryRun=true` 只返回计划、零请求 |

## 服务商兼容

| provider | 默认 Endpoint | region 示例 | 默认寻址 | 说明 |
|---|---|---|---|---|
| `aliyun` | `s3.oss-{region}.aliyuncs.com` | `cn-hangzhou` | virtual | 阿里云 OSS 的 S3 接口**只支持 virtual-hosted**；不支持 aws-chunked，本插件统一定长 body |
| `tencent` | `cos.{region}.myqcloud.com` | `ap-guangzhou` | virtual | 腾讯云 COS 支持 SigV4，AWS SDK 可直连 |
| `aws` | `s3.{region}.amazonaws.com` | `us-east-1` | virtual | Bucket 名带点号时 TLS 通配符不匹配，建议改 `addressingStyle=path` |
| `jd` | `s3.{region}.jdcloud-oss.com` | `cn-north-1` | path | 京东云官方示例使用 path 风格；也可显式改 virtual |
| `custom` | 必须手填 | 自定 | path | 其他 S3 兼容服务（MinIO、Ceph 等），需使用域名 |

`endpoint` 留空时按 `provider + region` 推导。填写时只写 host（可带端口），不要带 `https://`、路径或 Bucket 前缀；四家还会校验域名前后缀，防止把阿里云地址误配给腾讯云。

## 配置

在「插件管理 > 配置」中以表格维护实例，每行一个账号在一个地域：

| 列 | 说明 |
|---|---|
| 名称 | 工具参数 `instance`；字母、数字、`_`、`-`，1–32 位，不可重复 |
| 服务商 | `aliyun` / `tencent` / `aws` / `jd` / `custom` |
| 地域 | 参与 SigV4 签名，必须与 Bucket 所在地域一致，如 `cn-hangzhou` |
| Endpoint | 可空；空则按服务商+地域推导；`custom` 必填；不能是裸 IP |
| AccessKey ID | 对应云账号 / RAM / IAM 用户的 AK |
| AccessKey Secret | 加密保存且不回显；留空表示保持原值 |
| Session Token | 可选，仅 STS 临时凭证时填写；参与 `x-amz-security-token` 签名 |
| 寻址方式 | 可空；`virtual` / `path`，空时按服务商默认（京东云与 custom 为 path） |
| 允许写入 | 默认关闭。关闭时 `put` / `copy` / `delete` / `presign(PUT)` 不发任何请求 |

其他配置：

- `defaultInstance`：省略 `instance` 时使用，必须与表格名称一致；只有一个实例时可留空。
- `requestTimeoutSeconds`：单请求超时，默认 10 秒（3–30）；单次调用总预算 20 秒。
- `presignExpiresSeconds`：预签名有效期的默认值，默认 600 秒（60–3600）。
- `maxGetBytes`：文本单次读取上限，默认 65536（1024–1048576）。
- `maxPutBytes`：`put` 文本上限，默认 262144（1024–2097152）。
- `allowHttpEndpoint`：仅供本地 mock 测试，允许 `custom` 实例使用 `http://127.0.0.1:端口`；生产保持关闭。
- `debug`：开启后向 worker stderr 打印方法 / 主机 / 路径 / 状态 / 耗时，**不打印 Authorization、AK、SK 或预签名签名串**。

配置有任何一行不合法（名称重复、endpoint 不是裸域名、provider 与 endpoint 不匹配、阿里云选 path、超过 10 行等），整个插件进入配置错误状态：所有联网 action 直接报错且**零请求**。

## 读语义

**文本对象**（`Content-Type` 以 `text/` 开头，或含 json/xml/csv/javascript/yaml，或扩展名在 `txt/log/md/json/xml/csv/yml/yaml/ini/conf/html/js/ts/java/py/sql/sh/...` 内）：

1. 先 HEAD 取元数据（大小、类型、ETag、自定义元数据）。
2. 再用 `Range: bytes={offset}-{offset+length-1}` 读一段，按 UTF-8 解码。
3. 结果包含 `text` / `bytes` / `totalSize` / `truncated` / `nextOffset`；未读完时用 `nextOffset` 继续。

**二进制对象**：不发 GET，直接返回预签名 GET URL：

- 结果顶层 `fileUrl`、`fileName`、`mimeType`、`size`、`presignExpiresAt`；
- 平台会下载 `fileUrl` 并登记为会话附件（单文件上限 50MB），对话里以附件形式呈现；
- 想按文本查看时传 `asText=true`；文本对象想额外挂附件时传 `attach=true`。

`presign` 只做本地签名、不发出请求；`PUT` 链接可以让持有者在有效期内覆盖对象，所以同样需要 `allowWrite=true` + `confirm=true`。

## 写入门禁

写入分两道闸，任一不满足都**不建立连接**：

1. 实例上 `allowWrite=true`（默认关闭）；
2. 调用参数 `confirm=true`，表示已经向用户展示过目标 Bucket / Key 并取得同意。

`delete` 建议先用 `dryRun=true` 把待删 Key 列表展示给用户，再执行。删除是幂等的：服务端返回 404 也计入 `deleted`。

`put` 只接受 UTF-8 文本 `content`（默认 256KB），不支持传服务器本地路径，也不支持从任意 URL 拉取上传，避免越权读盘与 SSRF。`ifAbsent=true` 时先 HEAD 探测，已存在就报错且不覆盖。

## 错误与排错

工具会解析响应体 XML 的 `<Code>` / `<Message>` / `<RequestId>`，并附 `x-amz-request-id` / `x-oss-request-id` / `x-cos-request-id`：

| 现象 | 处理 |
|---|---|
| 403 `SignatureDoesNotMatch` | 核对 AccessKey Secret、`region` 是否与 Bucket 一致、本机时间是否准确（偏差需在 15 分钟内） |
| 403 `InvalidAccessKeyId` | AK 不存在或已禁用 |
| 403 `RequestTimeTooSkewed` | 校准系统时钟 |
| 403 `AccessDenied` | RAM / IAM 权限不足。读需要 ListBuckets + ListBucket + GetObject，写需要 PutObject + DeleteObject |
| 301 / 307 + `x-amz-bucket-region` | Bucket 在别的地域，把实例的 `region` 改成响应头给出的值 |
| 404 `NoSuchBucket` / `NoSuchKey` | 资源不存在；注意 S3 对无权限资源也常返回 404 |
| 400 `AuthorizationHeaderMalformed` | `region` 与 Bucket 所在地域不一致 |
| 400 提示不要使用 aws-chunked / 需要 Content-Length | 阿里云 OSS 特有；本插件统一定长发送，若出现请确认中间代理没有改成 chunked |
| HTML 错误页 | Endpoint 或反向代理配置不对，消息里只保留页面 `<title>` |

`HEAD` 请求按 HTTP 规范没有响应体，所以 `stat` 类错误只能按状态码给出提示（如 403 统一提示「鉴权失败」）。

## 本地编译与测试

需要 JDK 21（`--release 21`）：

```bash
JAVA_HOME="/c/Program Files/Java/openjdk-21.0.1"
cd rule-engine/plugin-samples/s3-plugin
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -cp src/main/java -d target/test-classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/s3/ObjectTool.java \
  src/test/java/cn/xjbpm/rule/plugin/s3/S3MockServerTest.java \
  src/test/java/cn/xjbpm/rule/plugin/s3/S3LiveProbe.java
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes cn.xjbpm.rule.plugin.s3.S3MockServerTest
```

`S3MockServerTest` 会启动两个本地 HttpServer，并用**独立实现的 SigV4 参考校验器**逐请求复算签名；签名、路径 / query 编码、预签名、分页、Range、写入门禁、错误映射、脱敏、多实例隔离、配置校验共 287 项断言。签名一有不规范，mock 会直接返回 403 `SignatureDoesNotMatch`，不会自我验证。

打包（生成 `s3.zip`，不含本地 `api/PluginTool.java`）：

```bash
"$JAVA_HOME/bin/javac" -encoding UTF-8 --release 21 -d target/packager \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
"$JAVA_HOME/bin/java" -cp target/packager cn.xjbpm.rule.plugin.build.PluginPackager .
```

## 真实环境验证

方式一：在插件管理页填好实例（AK/SK 是加密列），然后执行 `test-cases/object.json` 里的只读用例。

方式二（不经过平台）：把凭据写进本地 `s3-live.properties`，跑联调探针：

```properties
provider=aliyun
region=cn-hangzhou
endpoint=
addressingStyle=
accessKeyId=...
accessKeySecret=...
sessionToken=
bucket=your-bucket
prefix=
```

```bash
"$JAVA_HOME/bin/java" -Dstdout.encoding=UTF-8 -cp target/test-classes \
  cn.xjbpm.rule.plugin.s3.S3LiveProbe s3-live.properties
# 需要在 __xj_probe/ 前缀下试写并立即删除同一个 Key 时再加 --write
```

探针默认只跑 `buckets → objects → stat → get`，只会打印对象名 / 大小 / 类型 / 前若干行文本，不打印任何密钥或签名。

**凭据只能写进本地属性文件或插件配置，不要粘贴到对话里。**

## 明确不做

- 不创建 / 删除 Bucket，不改 ACL、Bucket Policy、生命周期、版本控制、静态网站。
- 不做分片上传（multipart）、断点续传、并发分块下载。
- 不支持上传服务器本地文件或从任意 URL 拉取上传。
- 不支持 COS / OSS 原生签名（q-sign / OSS V1），只走 S3 兼容的 SigV4。
- 不支持自定义域名 / CDN / HTTP 代理；`sessionToken` 已覆盖 STS 临时凭证。
- 不内联大于 `maxGetBytes` 的对象内容；不把密钥或预签名签名串写入错误与日志。
