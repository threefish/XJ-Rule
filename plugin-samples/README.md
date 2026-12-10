# 插件系统使用指南

## 概述

插件系统允许开发者创建、上传和管理模块化的 LLM 工具插件。每个插件包含一个或多个工具，可以自动注册到 AI 助手的可用工具列表中。

## 示例插件

### 插件模板（template-plugin）⭐ 从模板开始

插件管理页「下载模板」下载的就是这个工程，包含 `plugin.json`、`pom.xml`、`Skill.md`、`README.md`、
`config.example.json`、打包工具、测试用例和两个工具：

- `echo`：最小工具，无配置，验证上传/编译/参数传递
- `http_request`：通过 `configure` 读取加密配置（`baseUrl` + `apiKey`）调用第三方 API，并演示响应截断

```bash
cp -r plugin-samples/template-plugin plugin-samples/my-plugin
cd plugin-samples/my-plugin
mvn -q package
```

详见 [template-plugin/README.md](template-plugin/README.md) 与 [template-plugin/Skill.md](template-plugin/Skill.md)。

### 360搜索插件（360-search-plugin）

国内可用的网络搜索插件，基于 360 搜索（so.com），无需 API Key。

**快速开始：**

```bash
cd plugin-samples/360-search-plugin

# 本地测试
./run-test.sh    # Linux/Mac
run-test.bat     # Windows
```

详见 [360-search-plugin/README.md](360-search-plugin/README.md)

### 文生图插件（siliconflow-image）

基于硅基流动 SiliconFlow `POST /v1/images/generations` 的文生图插件，工具 `generate_image` 返回图片 URL。
API Key 通过插件配置（`plugin.json` 的 `config.apiKey`，插件管理页填写、加密存储）传递，
本地调试可回退环境变量 `SILICONFLOW_API_KEY`，详见
[siliconflow-image-plugin/README.md](siliconflow-image-plugin/README.md)。

### 文件服务插件（webdav-plugin / ftp-plugin）

两个多实例文件插件，读写云端文件，二进制下载通过插件产出目录自动挂为会话附件：

- `webdav-plugin`：标准 WebDAV，兼容 Nextcloud / ownCloud / 坚果云 / 群晖；工具 `resource`
- `ftp-plugin`：FTP / 显式 FTPS / 隐式 FTPS；工具 `file`

两者默认只读，写入需实例 `allowWrite=true` 且调用 `confirm=true`，`delete` 支持 `dryRun`。
详见 [webdav-plugin/README.md](webdav-plugin/README.md) 与 [ftp-plugin/README.md](ftp-plugin/README.md)。

## 插件结构

```
my-plugin/
├── plugin.json              # 插件清单
├── tools/
│   └── my_tool.json         # 工具定义 (OpenAI function schema)
├── src/main/java/
│   ├── cn/xjbpm/rule/plugin/api/
│   │   └── PluginTool.java  # 接口副本（仅用于本地开发，打包时排除）
│   └── mytool/
│       └── MyTool.java      # Java 实现 (实现 PluginTool 接口)
├── test-cases/
│   └── case1_basic.json     # 测试用例（JSON 格式）
└── pom.xml                  # Maven 构建配置（可选）
```

**注意：** 打包脚本已移至 `test/` 目录，不在插件项目中。

## 快速开始

### 1. 创建插件项目

从插件模板开始（也可以在插件管理页点「下载模板」拿到同一份工程）：

```bash
cp -r plugin-samples/template-plugin my-new-plugin
cd my-new-plugin
```

### 2. 修改插件清单

编辑 `plugin.json`:

```json
{
  "name": "my-plugin",
  "displayName": "我的插件",
  "version": "1.0.0",
  "author": "你的名字",
  "description": "插件描述",
  "tools": ["my_tool"]
}
```

### 3. 声明插件配置（可选，涉及密钥时必做）

插件需要 API Key、服务地址等配置时，在 `plugin.json` 增加 `config`（形状与工具定义一致，追加 UI 提示字段）：

```json
{
  "name": "my-plugin",
  "tools": ["my_tool"],
  "config": {
    "title": "我的插件配置",
    "properties": {
      "apiKey": {
        "type": "string", "title": "API Key", "secret": true, "required": true,
        "description": "在服务商控制台生成"
      },
      "baseUrl": {
        "type": "string", "title": "接口地址",
        "default": "https://example.com/api", "format": "uri"
      }
    },
    "required": ["apiKey"]
  }
}
```

- `properties[].type` 仅支持 `string / integer / number / boolean`；`string` 可加 `enum` 渲染下拉。
- `secret: true` 的字段在管理页用密码框输入、保存后不回显，**且不允许同时写 `default`**（避免密钥落进 plugin.json）。
- `required` 必须是 `properties` 的子集。必填项缺失时宿主直接阻止执行，插件保持启用但卡片显示「待配置」。
- 配置值加密落库（AES/GCM），不进入工具 schema、不进 LLM 上下文、不进导出包。
- 新增配置示例见 [pixabay-plugin/config.example.json](pixabay-plugin/config.example.json)。

**禁止把密钥写死在源码或 `plugin.json` 里**：导出 ZIP 会带上源码，schema 也会原样进入导出包。

### 4. 定义工具

编辑 `tools/my_tool.json`:

```json
{
  "name": "my_tool",
  "className": "cn.xjbpm.rule.plugin.mytool.MyTool",
  "description": "工具描述",
  "properties": {
    "param1": {"type": "string", "description": "参数1"}
  },
  "required": ["param1"]
}
```

**重要：** `className` 字段是必需的，必须指向实现 `PluginTool` 接口的完整类名。

### 5. 实现工具逻辑

在 `src/main/java/cn/xjbpm/rule/plugin/mytool/` 创建 `MyTool.java`:

```java
package cn.xjbpm.rule.plugin.mytool;

import cn.xjbpm.rule.plugin.api.PluginTool;
import java.util.Map;
import java.util.LinkedHashMap;

public class MyTool implements PluginTool {

    private String apiKey;

    /** 只实现声明了 config 的插件才需要；宿主在 execute 前调用。 */
    @Override
    public void configure(Map<String, Object> config) {
        Object value = config == null ? null : config.get("apiKey");
        String configured = value == null ? null : String.valueOf(value).trim();
        this.apiKey = configured == null || configured.isEmpty()
                ? System.getenv("MY_API_KEY")
                : configured;
    }

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        String param1 = (String) args.get("param1");
        if (param1 == null || param1.trim().isEmpty()) {
            throw new IllegalArgumentException("param1 不能为空");
        }
        if (apiKey == null) {
            throw new IllegalStateException("未配置 API Key：请在插件管理 > 配置中填写 apiKey");
        }

        // 你的业务逻辑
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("result", "hello " + param1);
        return result;
    }
}
```

**配置读取优先级：** `configure` 注入值 > 环境变量 > 代码默认值。这样同一份代码既能跑在宿主里，也能脱离宿主
用 `new MyTool().configure(Map.of())` + 环境变量独立调试。`config` 是只读快照，只包含 schema 中声明过的 key。
不要在 `execute` 里打印配置值，宿主只能对已知明文做脱敏，编码或哈希后的密钥无法识别。

**包命名规则：**
- 固定前缀：`cn.xjbpm.rule.plugin.`
- 子包名：小写，与工具名对应（如 `search_360` → `search360`）
- 类名：PascalCase（如 `Search360Tool`）

**注意：** 插件项目中已包含 `PluginTool` 接口副本（位于 `src/main/java/cn/xjbpm/rule/plugin/api/`），方便本地编译和测试。打包时该接口会被自动排除，运行时使用宿主应用提供的版本。

### 5.1 产出文件（可选）

需要把二进制文件（PDF、图片、压缩包等）交给用户的插件，不要返回 base64 或大段文本，而是写入宿主注入的产出目录：

```java
Object raw = config.get("__artifactDir");           // 可能是 null（如脱离宿主本地调试）
if (raw == null) {
    throw new IllegalStateException("当前执行环境未提供插件产出目录，无法下载文件");
}
Path target = Path.of(raw.toString()).resolve("report-2026-10.pdf");  // 同一目录内取唯一文件名
Files.copy(inputStream, target);
```

约定：

- `__artifactDir` 由执行器注入到 `configure` 的配置快照里，**不要**在 `plugin.json` 的 schema 中声明，也不能持久化。
- 工具执行结束后，宿主只登记该目录**顶层**的普通文件（不跟随符号链接）：最多 20 个，单文件上限 50MB（图片 10MB），空文件跳过，子目录忽略；登记后目录会被删除。
- 登记结果会以 `fileAttachments` / `fileId` 回填到工具结果里，对话中以附件呈现。
- 产出目录不可依赖时（`null`）应直接报错，不要退化成把二进制塞进 JSON。

### 6. 编写测试用例

**文件名必须等于工具名**（例如 `test-cases/my_tool.json`），内容是一个用例数组：

```json
[
  {
    "name": "正常情况",
    "input": {
      "param1": "world"
    }
  }
]
```

宿主按「文件名（去掉 `.json`）== 工具名」关联用例；文件名不一致时，「运行全部测试」会显示无测试用例。
支持字符串、数字、布尔值、对象等参数。

### 7. 打包上传

**使用 Java 打包工具（跨平台，推荐）：**

在插件项目根目录运行：

```bash
# 编译打包工具
javac -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java

# 运行打包（生成 ZIP 文件）
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager .
```

**或使用 Maven：**

```bash
mvn test-compile exec:java \
  -Dexec.mainClass="cn.xjbpm.rule.plugin.build.PluginPackager" \
  -Dexec.args="."
```

**或手动打包（Linux/Mac）：**

```bash
cd my-plugin
zip -r ../my-plugin.zip plugin.json tools/ src/ test-cases/ \
  --exclude "src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java"
```

生成的 ZIP 文件可以通过 Web UI 上传到系统。

## 打包工具说明

Java 打包工具位于 `src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java`：

**特点：**
- 跨平台（Windows/Linux/Mac 通用）
- 自动读取 `plugin.json` 获取插件名
- 自动排除 `PluginTool.java` 接口副本
- 打包运行时必需文件（plugin.json, tools/, src/main/java/, test-cases/）
- 模板工程中的打包工具还会附带 `pom.xml`、`README.md`、`Skill.md`、`config.example.json`（宿主上传时忽略多余文件）

**用法：**

```bash
# 在项目根目录运行
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager .

# 或指定其他插件目录
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager /path/to/other-plugin
```

**为什么用 Java 实现？**

- 避免平台限制（无需 PowerShell、bash 等）
- 与项目技术栈一致
- 便于扩展和维护

## 开发流程

### 本地编译验证

```bash
mvn compile
```

### 本地运行测试（无需上传）

插件项目包含完整的 `PluginTool` 接口副本和测试类，可以独立编译和运行：

**方式一：使用便捷脚本**

```bash
# Linux/Mac
./run-test.sh

# Windows
run-test.bat
```

**方式二：手动编译运行**

```bash
# 1. 编译主代码
javac -d target/classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/mytool/MyTool.java

# 2. 编译测试代码
javac -cp target/classes \
  -d target/test-classes \
  src/test/java/MyToolTest.java

# 3. 运行测试
java -cp "target/classes:target/test-classes" MyToolTest
```

测试用例位于 `test-cases/` 目录，每个 JSON 文件代表一个测试场景。修改测试参数后重新运行即可验证插件逻辑。

### 上传到系统

1. 访问 **AI 集成 > 插件管理**
2. 点击「下载模板」获取完整模板工程（含 `pom.xml`、`Skill.md`、配置与密钥示例，可选）
3. 点击「上传插件」选择生成的 ZIP 文件
4. 上传时按钮显示"处理中..."，等待后端解析、编译、注册
5. 上传成功后查看插件卡片，确认工具数量正确

### 更新已有插件

升级时用卡片上的「更新」按钮上传新版 ZIP，不要先删除：

- 身份是 `plugin.json` 的 `name`。同名上传会就地覆盖工具代码、工具定义和配置声明，**已配置的参数原样保留**。
- 如果新包的 `name` 改了，系统会当成新插件插入一行，旧配置留在旧插件上不会自动迁移。
- 如果新版本改了 `config.properties` 的 key（改名或删除），旧值仍在数据库里，但界面只展示新声明过的 key，看起来像"配置没了"——升级前尽量保持 key 稳定。
- 「删除」会连已配置的参数一起删掉，无法恢复。

### 查看工具详情与配置

点击插件卡片上的眼睛图标，右侧抽屉有三个页签：
- **工具**：工具名、完整类名、功能描述、参数列表
- **配置**：按 `plugin.json` 的 `config` schema 动态渲染表单；secret 字段保存后不回显，留空表示不修改，
  可点「清除」删除已配置的值；未配置必填项时顶部 Alert 提示缺哪些 key
- **测试**：选择工具、填参数，直接执行

### 导出备份

点击插件卡片上的导出按钮，下载插件 ZIP 文件。导出内容包含 `plugin.json`、工具定义、**源码**与测试用例，
其中 `config` 只有字段声明（schema），不含任何已填写的配置值。旧版本导出包或数据库备份仍可能含历史密钥，
拿到旧包后请到对应平台轮换密钥。

## API 参考

### PluginTool 接口

```java
package cn.xjbpm.rule.plugin.api;

import java.util.Map;

public interface PluginTool {
    /**
     * 注入插件配置（来自 plugin.json 的 config 声明）。
     * 默认空实现，未声明 config 的插件无需关心；已上传的旧插件无需重新编译。
     * @param config 只读快照，只包含 schema 中声明的 key，默认值与已保存值已合并
     */
    default void configure(Map<String, Object> config) {
    }

    /**
     * 执行工具逻辑
     * @param args 参数 Map，key 与工具定义 JSON 中的 properties 对应
     * @return 任意可序列化为 JSON 的对象
     */
    Object execute(Map<String, Object> args) throws Exception;
}
```

### 返回值格式

- `Map<String, Object>` — 推荐，结构清晰
- `List<?>` — 列表数据
- `String` — 简单文本
- 任何可被 Jackson 序列化的对象

### 异常处理

抛出异常会被捕获并返回给 LLM 作为错误信息：

```java
if (query == null || query.isEmpty()) {
    throw new IllegalArgumentException("query 参数不能为空");
}
```

## 安全限制

- **执行超时**: 30 秒
- **依赖限制**: 只能使用 JDK 标准库和宿主应用 classpath 上的库
- **隔离机制**: 每个插件独立 ClassLoader，互不干扰

## 常见问题

### 缺少工具实现文件

确保 Java 文件在正确的包路径下：`src/main/java/cn/xjbpm/rule/plugin/{子包}/{类名}.java`

### className 不匹配

检查 `tools/*.json` 中的 `className` 是否与实际类的完整路径完全一致。

### 编译失败

确保使用 JDK 21 编译，并且 `PluginTool` 接口在 classpath 上。
