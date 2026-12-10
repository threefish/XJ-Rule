# 插件模板（HTTP + 密钥配置）

一个可直接改名使用的完整插件工程，覆盖插件开发的全部要素：

- `plugin.json`：插件清单 + **加密配置声明**（`baseUrl`、`apiKey`、鉴权头、超时）
- `pom.xml`：Java 21 Maven 工程，本地编译用
- `Skill.md`：插件开发 Skill，给编码助手/开发者看的完整规范
- `config.example.json`：配置 schema 示例（只有字段定义，没有任何真实密钥）
- 两个工具：`echo`（无配置）与 `http_request`（使用配置中的密钥调用第三方 API）
- 测试用例、打包工具、README

## 目录结构

```
template-plugin/
├── plugin.json                     # 插件清单（含 config 声明）
├── pom.xml                         # Maven 配置（Java 21）
├── README.md                       # 本文件
├── Skill.md                        # 插件开发 Skill
├── config.example.json             # 配置 schema 示例
├── tools/
│   ├── echo.json                   # 无配置工具定义
│   └── http_request.json           # 使用配置的工具定义
├── src/main/java/cn/xjbpm/rule/plugin/
│   ├── api/PluginTool.java         # 接口副本（仅本地编译，打包时排除）
│   └── template/
│       ├── EchoTool.java
│       └── HttpRequestTool.java
├── src/test/java/cn/xjbpm/rule/plugin/build/
│   └── PluginPackager.java         # 打包工具
└── test-cases/
    ├── echo.json                   # echo 的测试用例（数组）
    └── http_request.json           # http_request 的测试用例（需要配置 + 网络）
```

## 快速开始

1. 复制目录并改名：

   ```bash
   cp -r plugin-samples/template-plugin plugin-samples/my-plugin
   cd plugin-samples/my-plugin
   ```

2. 修改 `plugin.json` 的 `name`（`[a-z0-9-]+`）、`displayName`、`description`、`tools`。
3. 按需修改或新增 `tools/*.json` 与对应的 Java 类（包路径保持 `cn.xjbpm.rule.plugin.{子包}`）。
4. 编译检查：

   ```bash
   mvn -q package
   ```

5. 打包成可上传的 ZIP：

   ```bash
   javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
   java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
   ```

   生成 `<plugin-name>.zip`，包含 `plugin.json`、`tools/`、`src/main/java/`、`test-cases/`，
   以及 `pom.xml`、`README.md`、`Skill.md`、`config.example.json`（上传时宿主会忽略多余文件）。

6. 在「插件管理」页上传，卡片会显示「待配置」；进入详情 → 配置，填写 `baseUrl` 与 `apiKey` 后即可执行。

## 配置说明

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `baseUrl` | string，必填，默认 `https://httpbin.org` | 请求基础地址 |
| `apiKey` | string，必填，`secret: true` | 加密存储、界面不回显、不进入 LLM 工具 schema |
| `authHeader` | string，默认 `Authorization` | 密钥放在哪个请求头 |
| `authScheme` | string，默认 `Bearer` | 拼在密钥前的前缀，留空则直接使用密钥 |
| `timeoutSeconds` | integer，默认 15 | 请求超时 |
| `maxResponseChars` | integer，默认 4000 | 响应体截断长度 |

配置读取优先级（在插件代码中）：

```
configure() 注入值  >  环境变量  >  代码默认值
```

本地单独运行工具类时，可设置 `DEMO_PLUGIN_API_KEY`、`DEMO_PLUGIN_BASE_URL` 代替宿主注入。

## 工具示例

`echo`：

```json
{ "message": "hello plugin", "uppercase": true }
```

`http_request`（需要先配置 `baseUrl` 和 `apiKey`）：

```json
{ "path": "/bearer", "method": "GET" }
```

返回：

```json
{ "status": 200, "elapsedMs": 320, "request": "GET https://httpbin.org/bearer", "truncated": false, "body": "..." }
```

## 安全约定

- **禁止**把密钥写进源码、`plugin.json`、测试用例或聊天参数。
- `secret: true` 的字段不能设置 `default`，值由管理员在插件管理页填写，AES/GCM 加密落库。
- 配置不会进入工具 schema、LLM 上下文、聊天记录或导出包；宿主会对结果和错误中的已知密钥做脱敏。
- 插件自身不要打印配置；异常信息里也不要拼接密钥。
- 导出包包含源码，历史版本或备份中可能出现旧密钥，泄露后请到对应平台轮换。

## 维护说明

仓库内置的「下载模板」ZIP 由本目录生成：

```bash
python - <<'PY'
import zipfile, pathlib
root = pathlib.Path("plugin-samples/template-plugin")
out = pathlib.Path("rule-engine/service-runner/src/main/resources/plugin-template/plugin-template.zip")
out.parent.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for p in root.rglob("*"):
        if p.is_file() and "target" not in p.parts and p.suffix != ".zip":
            z.write(p, p.relative_to(root).as_posix())
PY
```

修改模板后重新执行上述命令并重启后端即可。
