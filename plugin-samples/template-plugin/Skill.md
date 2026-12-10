# 插件开发 Skill（xJ-Rule / xj-rule-engine）

按本 Skill 可以独立完成一个可上传、可测试、可安全持有密钥的插件。
当前目录就是一个可运行的完整模板：`echo` 演示基本参数，`http_request` 演示加密配置的使用。

## 1. 运行模型

- 插件是 ZIP：宿主解析 `plugin.json`、`tools/*.json`、`src/main/java/**/*.java`、`test-cases/*.json`。
- 宿主用 JDK 编译器现场编译源码，再用独立 `URLClassLoader` 加载，工具实例每次调用都会新建：
  `newInstance()` → `configure(config)` → `execute(args)`。
- 工具的注册名是 `plugin_<pluginKey>_<toolName>`，其中 `pluginKey` 是 `plugin.json` 的 `name`。
- 插件代码可以使用宿主已有的依赖（Spring Boot、Jackson、Jsoup、Hutool 等），但**不能自带外部 JAR**。
- ZIP 限制：最多 200 个条目、解压后不超过 50 MB。

## 2. 项目结构

```
my-plugin/
├── plugin.json                  # 必需：插件清单 + 配置声明
├── tools/
│   └── my_tool.json             # 每个工具一个定义文件
├── src/main/java/cn/xjbpm/rule/plugin/
│   ├── api/PluginTool.java      # 接口副本，仅本地编译；打包时排除
│   └── mytool/MyTool.java       # 工具实现，包路径固定前缀 cn.xjbpm.rule.plugin.
├── src/test/java/cn/xjbpm/rule/plugin/build/
│   └── PluginPackager.java      # 打包工具
├── test-cases/
│   └── my_tool.json             # 文件名必须等于工具名，内容是数组
├── pom.xml                      # 本地编译用（宿主不读取）
├── README.md / Skill.md         # 文档（宿主忽略）
└── config.example.json          # 配置 schema 示例，禁止放真实密钥
```

## 3. plugin.json

```json
{
  "name": "my-plugin",
  "displayName": "我的插件",
  "version": "1.0.0",
  "author": "your-name",
  "description": "插件描述",
  "tools": ["my_tool"]
}
```

约束：

- `name` 只允许 `[a-z0-9-]+`，全局唯一，也是插件目录名和工具名前缀。
- `tools` 中的每一项必须在 `tools/` 下有同名 `.json`，且与定义里的 `name` 一致。

### 3.1 配置声明（config）

插件需要 API Key、服务地址等配置时增加 `config`：

```json
"config": {
  "title": "我的插件配置",
  "properties": {
    "apiKey":  { "type": "string", "title": "API Key", "secret": true, "required": true,
                 "description": "控制台生成，值加密存储、不回显" },
    "baseUrl": { "type": "string", "title": "接口地址",
                 "default": "https://example.com/api", "format": "uri" },
    "timeout": { "type": "integer", "title": "超时（秒）", "default": 15,
                 "minimum": 1, "maximum": 60 }
  },
  "required": ["apiKey"]
}
```

规则：

- 字段 `type` 仅支持 `string / integer / number / boolean`；`string` 可用 `enum` 渲染下拉。
- `default` 必须与类型一致且为标量；**`secret: true` 不允许同时设置 `default`**（避免密钥写进清单）。
- `required`（顶层）必须是 `properties` 的子集；缺失必填项时宿主会阻止执行并提示补全。
- 非法 schema 会让上传/保存直接失败，并返回具体字段错误。
- 配置值不会进入工具 schema、LLM 上下文、聊天记录；导出包只包含 schema，不包含值。
- 管理页中 secret 字段留空表示不修改，清空需要使用「清除已配置的值」。

## 4. tools/{tool_name}.json

```json
{
  "name": "my_tool",
  "className": "cn.xjbpm.rule.plugin.mytool.MyTool",
  "description": "给 LLM 看的功能描述，说明何时该调用",
  "properties": {
    "query": { "type": "string", "description": "查询关键词" },
    "limit": { "type": "integer", "description": "返回条数，默认 5", "default": 5 }
  },
  "required": ["query"]
}
```

- `className` 必须是完整类名，且对应 `src/main/java` 下的真实源码文件。
- `properties` 会原样成为 LLM 工具参数 schema，**不要放密钥**。
- 描述要写清楚用途、输入含义与返回形态，这是模型选择工具的主要依据。

## 5. Java 实现

接口契约：

```java
public interface PluginTool {
    default void configure(Map<String, Object> config) { }
    Object execute(Map<String, Object> args) throws Exception;
}
```

- `configure` 接收只读配置快照，只有 `plugin.json` 声明了的 key 才会出现；默认实现为空。
- 读取优先级建议：`configure 注入值 > 环境变量 > 代码默认值`，方便脱离宿主单独调试。
- 不要在类里保存静态可变配置：实例每次调用都会重建。
- **一个工具一个源文件**：宿主只编译与 `className` 同名的那个 `.java`，同包的其它源文件不会被编译。
  辅助逻辑请写成工具类内部的静态内嵌类。

带配置的 HTTP 示例（与 `HttpRequestTool` 同构）：

```java
package cn.xjbpm.rule.plugin.mytool;

import cn.xjbpm.rule.plugin.api.PluginTool;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

public class MyTool implements PluginTool {

    private String apiKey;
    private String baseUrl = "https://example.com";

    @Override
    public void configure(Map<String, Object> config) {
        Map<String, Object> values = config == null ? Map.of() : config;
        Object key = values.get("apiKey");
        apiKey = key != null ? key.toString().trim() : System.getenv("MY_PLUGIN_API_KEY");
        Object url = values.get("baseUrl");
        if (url != null && !url.toString().isBlank()) {
            baseUrl = url.toString().trim();
        }
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未配置 apiKey：请在插件管理 > 配置中填写，或设置环境变量 MY_PLUGIN_API_KEY");
        }
        String path = args.get("path") == null ? "/" : args.get("path").toString();

        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + apiKey)
                .GET()
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", response.statusCode());
        result.put("body", response.body());
        return result;
    }
}
```

约定：

- 成功返回 `Map` / `List` 等可序列化结构，字段用 `LinkedHashMap` 保持顺序；不要返回 `null`。
- 失败抛出 `IllegalArgumentException`（参数问题）或 `IllegalStateException`（未配置/状态问题）。
- HTTP 请求设置超时（插件执行默认 30 秒超时），大响应要截断后再返回。
- 不要打印、返回或拼接配置中的密钥；宿主只能对已知原文做尽力脱敏。

## 6. 测试用例

文件名必须等于工具名（`test-cases/my_tool.json`），内容为数组：

```json
[
  {
    "name": "基础查询",
    "input": { "query": "hello", "limit": 3 }
  }
]
```

上传后可在「插件详情 → 测试」里单选执行或「运行全部测试」。需要配置的用例请确保先填好配置，
否则会被必填拦截；依赖公网的用例在没有网络时会失败，这是预期行为。

## 7. 编译与打包

```bash
# 本地编译检查
mvn -q package

# 打成可上传 ZIP（跨平台）
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

生成的 ZIP 根目录直接是 `plugin.json`，不要多套一层目录。打包工具会排除 `PluginTool.java` 接口副本，
并附带 `pom.xml`、`README.md`、`Skill.md`、`config.example.json`。

## 8. 上传与配置流程

1. 插件管理 → 上传插件，选择 ZIP。
2. 若声明了必填配置，卡片显示「待配置」，直接测试会返回“缺少必填配置”。
3. 打开插件详情 → 配置，填写密钥等值后保存（立即生效，无需重启或重新上传）。
4. 详情 → 测试，先跑 `echo` 这类无配置工具，再跑依赖密钥的工具。
5. 需要备份时分两种情况：导出包只含源码与配置 schema，不含配置值；密钥请另行保管。

密钥轮换：在管理页直接填入新值保存即可；旧值如果曾写进源码或导出包，请到服务商平台作废。

## 9. 常见错误

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 缺少工具定义文件 | `plugin.json` 的 tools 与 `tools/` 文件名不一致 | 改成同名 |
| 缺少工具实现文件 | `className` 与源码文件名不一致 | 确保类名、包路径、文件名一致 |
| 找不到符号 | 引用了同包的其它源文件 | 改成静态内嵌类，保持单文件 |
| 编译失败（GBK） | 源码含中文但未指定编码 | 用 `-encoding UTF-8`，Maven 已配置 |
| 测试无用例 | 用例文件名与工具名不一致 | 文件名必须为 `<toolName>.json` |
| 执行提示缺少必填配置 | 未在管理页填写，或刚清除了 secret | 打开配置页补全 |
| 401/403 | 密钥错误或鉴权头/前缀不对 | 检查 `authHeader`、`authScheme` 与服务商要求 |

## 10. 检查清单

- [ ] `plugin.json` 的 `name` 符合 `[a-z0-9-]+`
- [ ] `tools`、`tools/*.json` 的 `name`、文件名三者一致
- [ ] 每个 `className` 都有对应源文件，包路径以 `cn.xjbpm.rule.plugin.` 开头
- [ ] 需要密钥的字段声明为 `secret: true`，且没有 `default`
- [ ] 代码通过 `configure` 读取配置，并保留环境变量回退
- [ ] 没有把密钥写进源码、清单、测试用例或 README
- [ ] 参数校验、超时、响应截断齐全
- [ ] 至少一个测试用例，且文件名等于工具名
- [ ] ZIP 根目录直接是 `plugin.json`，不含 `PluginTool.java`
- [ ] 导出/备份后确认没有密钥明文
