# Plugin Development Skill

编写 xj-rule-engine 插件的标准流程。基于 Java 21 + ClassLoader 隔离架构，支持热插拔和 MCP 集成。

## 快速开始

```bash
# 复制完整模板（含 pom.xml、Skill.md、密钥配置示例）
cp -r rule-engine/plugin-samples/template-plugin plugin-samples/my-plugin
cd plugin-samples/my-plugin

# 修改文件内容和命名

# 打包（直接运行，无需参数）
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

## 项目结构

```
my-plugin/
├── plugin.json                    # 插件清单（必需）
├── tools/                         # 工具定义目录
│   └── my_tool.json              # 每个工具一个 JSON 文件
├── src/main/java/                 # Java 源码目录
│   └── cn/xjbpm/rule/plugin/      # 固定包前缀
│       └── mytool/               # 工具子包（小写）
│           └── MyTool.java       # 工具实现类
├── src/test/java/                 # 测试代码目录
│   └── cn/xjbpm/rule/plugin/build/
│       └── PluginPackager.java   # 跨平台打包工具
├── test-cases/                    # 测试用例目录
│   └── case1_basic.json          # 测试用例 JSON
└── target/                        # 编译输出目录（自动生成）
```

## 核心文件规范

### 1. plugin.json - 插件清单

```json
{
  "name": "my-plugin",              // 插件唯一标识，格式：[a-z0-9-]+
  "displayName": "我的插件",         // 显示名称
  "version": "1.0.0",               // 版本号
  "author": "your-name",            // 作者
  "description": "插件描述",         // 简短描述
  "tools": ["my_tool"]              // 工具名列表，对应 tools/ 目录下的文件名（不含 .json）
}
```

**约束：**
- `name` 只能包含小写字母、数字和连字符
- `tools` 数组中的每个元素必须在 `tools/` 目录有对应的 `.json` 文件

**插件配置（可选，`config`）：**

插件需要 API Key、服务地址等配置时，在 `plugin.json` 增加 `config`，形状与工具 `properties/required` 一致：

```json
"config": {
  "title": "我的插件配置",
  "properties": {
    "apiKey":  { "type": "string", "title": "API Key", "secret": true, "required": true,
                 "description": "控制台生成，值加密存储、不回显" },
    "baseUrl": { "type": "string", "title": "接口地址",
                 "default": "https://example.com/api", "format": "uri" }
  },
  "required": ["apiKey"]
}
```

- 类型仅支持 `string / integer / number / boolean`；`string` 可用 `enum` 渲染下拉
- `secret: true` 的字段不允许同时设置 `default`；必填项缺失时宿主阻止执行
- 配置值不进工具 schema、不进 LLM 上下文、不进导出包；**禁止把密钥写进源码或 `plugin.json`**
- 其它字段（`default`、`format`、`title`、`description`、`placeholder`、`minimum`/`maximum`）用于渲染管理页表单

### 2. tools/{tool_name}.json - 工具定义

```json
{
  "name": "my_tool",                                    // 工具名，与文件名一致
  "className": "cn.xjbpm.rule.plugin.mytool.MyTool",   // 完整类名（必需）
  "description": "工具功能描述，用于 LLM 理解何时调用",
  "properties": {                                       // 输入参数 schema（JSON Schema）
    "param1": {
      "type": "string",
      "description": "参数1的描述"
    },
    "param2": {
      "type": "integer",
      "description": "参数2的描述",
      "default": 10
    }
  },
  "required": ["param1"]                               // 必需参数列表
}
```

**参数类型支持：**
- `string` - 字符串
- `integer` - 整数
- `number` - 浮点数
- `boolean` - 布尔值
- `array` - 数组
- `object` - 对象

**关键规则：**
- `className` 必须指向实现 `PluginTool` 接口的类
- 包路径必须是 `cn.xjbpm.rule.plugin.{子包}` 格式
- 类名使用 PascalCase，包名使用 lowercase

### 3. Java 工具实现类

```java
package cn.xjbpm.rule.plugin.mytool;  // 固定包前缀 + 工具子包

import cn.xjbpm.rule.plugin.api.PluginTool;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;

/**
 * 工具功能描述（会被展示给开发者）
 */
public class MyTool implements PluginTool {

    @Override
    public Object execute(Map<String, Object> args) throws Exception {
        // 1. 参数校验
        String param1 = (String) args.get("param1");
        if (param1 == null || param1.trim().isEmpty()) {
            throw new IllegalArgumentException("param1 不能为空");
        }

        // 2. 可选参数带默认值
        int param2 = args.containsKey("param2") 
            ? ((Number) args.get("param2")).intValue() 
            : 10;

        // 3. 执行业务逻辑
        // ...

        // 4. 返回结果（Map/List/String 等可序列化对象）
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("data", yourData);
        return result;
    }
}
```

**接口契约：**
```java
public interface PluginTool {
    /** 注入 plugin.json config 声明的配置；默认空实现，未声明 config 的插件无需关注 */
    default void configure(Map<String, Object> config) {
    }

    Object execute(Map<String, Object> args) throws Exception;
}
```

**返回值规范：**
- 成功：返回 `Map<String, Object>` 或 `List<Map<String, String>>` 等结构化数据
- 失败：抛出异常（IllegalArgumentException, RuntimeException 等）
- 不要返回 null，至少返回空 Map/List

**最佳实践：**
- 使用 `LinkedHashMap` 保持字段顺序
- HTTP 请求设置超时（建议 10-30 秒）
- 添加 User-Agent 等必要 Header
- 敏感信息（API Key）通过插件配置（`config` + `configure`）传入，本地调试可回退环境变量；不要硬编码到源码或 `plugin.json`
- 读取优先级：`configure` 注入值 > 环境变量 > 代码默认值
- 不要在 `execute` 里打印配置值：宿主只能对已知明文做脱敏，编码/哈希后的密钥无法识别

### 5. test-cases/case1_basic.json - 测试用例

```json
{
  "name": "基础功能测试",
  "args": {
    "param1": "测试值",
    "param2": 5
  }
}
```

**打包：** 模板已包含 `PluginPackager.java`，在插件目录直接运行：
```bash
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

生成的 ZIP 文件会自动排除 `PluginTool.java` 接口副本。

## 开发流程

1. **复制模板** - `cp -r rule-engine/plugin-samples/360-search-plugin plugin-samples/my-plugin`
2. **修改 plugin.json** - 设置插件名、描述、工具列表
3. **定义工具** - 在 `tools/` 创建 JSON，声明 `className` 和参数 schema
4. **实现 Java 类** - 在 `src/main/java/cn/xjbpm/rule/plugin/{子包}/` 实现 `PluginTool` 接口
5. **编写测试用例** - 在 `test-cases/` 创建测试 JSON
6. **打包上传** - 运行 PluginPackager 生成 ZIP，在前端上传

### Step 7: 上传测试

在前端插件管理页面操作：

1. **下载模板**（可选）- 点击"下载模板"按钮获取 `360-search-plugin.zip` 作为参考
2. **上传插件** - 点击"上传插件"选择 ZIP 文件
   - 上传时按钮显示"处理中..."和加载动画
   - 后端会解析、编译、注册插件
3. **查看结果** - 上传成功后刷新列表，确认：
   - 插件卡片显示正常
   - 工具数量正确
   - 状态为"正常"
4. **查看工具** - 点击卡片上的眼睛图标，右侧抽屉展示工具详情卡片：
   - 工具名、完整类名
   - 功能描述
   - 参数列表（参数名、类型、描述、是否必需）
5. **导出备份** - 点击导出按钮下载插件 ZIP


### 错误：打包编译失败（GBK 编码错误）

**原因：** Java 文件包含中文注释，编译时未指定 UTF-8 编码

**解决：** 使用 `javac -encoding UTF-8` 编译：
```bash
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java
```

### 错误：缺少工具实现文件

**原因：** ZIP 中 Java 文件路径不正确

**解决：** 确保文件在 `src/main/java/cn/xjbpm/rule/plugin/...` 下

### 错误：工具类不存在

**原因：** className 与实际情况不匹配

**解决：** 检查 `tools/*.json` 中的 `className` 是否与实际类完全一致

### 错误：插件未找到工具

**原因：** 工具名不一致（LLM 调用名 vs 注册名）

**解决：** 确保 `plugin.json` 的 `tools` 数组、`tools/*.json` 的 `name` 字段、注册时的工具名一致

## 完整示例参考

优先参考 `plugin-samples/template-plugin`：
- 完整工程：`pom.xml`、`Skill.md`、`README.md`、`config.example.json`
- 两个工具：无配置的 `echo` + 使用加密配置的 `http_request`
- `configure` 注入、环境变量回退、响应截断、密钥不外泄
- `<toolName>.json` 形式的测试用例与打包工具

单工具、HTTP + HTML 解析的另一个例子见 `plugin-samples/360-search-plugin`。

## 高级主题

### 多工具插件

一个插件可以包含多个工具：

```json
// plugin.json
{
  "name": "multi-tool-plugin",
  "tools": ["tool_a", "tool_b", "tool_c"]
}
```

每个工具有独立的定义文件和实现类。

### 辅助类

**宿主只会编译与 `className` 同名的那一个源文件**：`PluginLoader.parseZip` 用简单类名匹配到工具源文件后，
仅把它放入送进 `javac` 的集合，同包的其它 `.java` 会被丢弃，引用它们会报「找不到符号」。

因此辅助逻辑请写成工具类内部的**静态内嵌类**，保持一个工具一个源文件：

```java
public class MyTool implements PluginTool {

    public Object execute(Map<String, Object> args) throws Exception {
        String json = Json.write(buildBody(args));   // 内嵌类可直接使用
        // ...
    }

    static final class Json {                        // 与工具类一起打包、一起编译
        static String write(Object value) { /* ... */ return ""; }
        static Object parse(String text) { /* ... */ return null; }
    }
}
```

参考 `plugin-samples/siliconflow-image-plugin`：JSON 读写以内嵌类 `GenerateImageTool.Json` 实现，
工具类保持单文件、纯 JDK。

ClassLoader 会加载 classes 目录下所有 `.class` 文件，但只有 `tools/*.json` 声明 `className` 的类会注册为工具。

**注意：** 打包时会自动排除 `cn/xjbpm/rule/plugin/api/PluginTool.java` 接口副本，该接口由宿主应用在运行时提供。

### 第三方依赖

**插件可以使用主项目的所有 Maven 依赖**（编译和运行时自动继承宿主 classpath）。

#### 常用依赖清单

**核心框架：**
- Spring Boot **3.5.7** (spring-boot-starter-web, spring-boot-starter-data-jpa)
- Spring Framework **6.2.14**
- Java **21** (JDK 21)

**JSON 处理：**
- Jackson Databind (spring-boot 自带)
- Jackson Datatype JDK8 / JSR310

**工具库：**
- Apache Commons Lang3 **3.20.0**
- Apache Commons Collections4 **4.4**
- Hutool **5.7.18** (`cn.hutool:hutool-all`)
- Lombok **1.18.42** (编译期注解)

**HTTP 客户端：**
- Spring RestTemplate (Spring Boot 自带)
- Jsoup **1.18.1** (HTML 解析)

**数据库：**
- MySQL Connector **8.0.33**
- SQLite JDBC **3.45.1.0**

**AI / MCP：**
- Spring AI **1.1.8** (MCP Server, Transformers Embedding)

**其他实用库：**
- Aviator **5.4.3** (表达式引擎)
- PDFBox **2.0.31** (PDF 文本提取)
- Flexmark **0.64.8** (HTML → Markdown)
- Commonmark **0.22.0** (Markdown → HTML)
- DingTalk SDK **1.3.12**

#### 使用示例

```java
import com.fasterxml.jackson.databind.ObjectMapper;  // JSON 处理
import org.apache.commons.lang3.StringUtils;         // 字符串工具
import cn.hutool.http.HttpUtil;                      // HTTP 请求
import org.jsoup.Jsoup;                              // HTML 解析
```

#### 限制

- ❌ 不支持插件独立的外部 JAR 依赖（需修改主项目 `pom.xml`）
- ⚠️ 版本冲突由主项目管理，插件不能覆盖已有依赖版本

## 检查清单

提交插件前确认：

- [ ] `plugin.json` 的 `name` 符合 `[a-z0-9-]+` 格式
- [ ] `tools/` 目录下每个工具都有对应的 `.json` 文件
- [ ] 每个工具定义的 `className` 指向真实存在的类
- [ ] Java 类实现 `PluginTool` 接口
- [ ] 包路径以 `cn.xjbpm.rule.plugin.` 开头
- [ ] 参数校验完整（必需参数非空检查）
- [ ] 需要密钥/服务地址的插件已在 `plugin.json` 声明 `config`，并通过 `configure` 读取
- [ ] 源码与 `plugin.json` 中没有真实密钥（导出包包含源码与 schema）
- [ ] 返回值是结构化数据（Map/List）
- [ ] 至少有一个测试用例
- [ ] `PluginPackager.java` 已复制到项目中
- [ ] ZIP 打包后验证结构正确（无多余层级，不含 `PluginTool.java`）

**上传前建议：**
- [ ] 先下载模板参考结构
- [ ] 本地验证 ZIP 内容（可用解压软件查看）
- [ ] 准备清晰的工具描述（LLM 调用依据）
