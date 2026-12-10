# 360搜索插件

## 概述

基于 360 搜索（so.com）的网络搜索插件。

## 插件结构

```
360-search-plugin/
├── plugin.json              # 插件清单
├── tools/
│   └── search_360.json      # 工具定义
├── src/main/java/
│   ├── cn/xjbpm/rule/plugin/api/
│   │   └── PluginTool.java  # 接口副本（仅用于本地开发，打包时排除）
│   └── search360/
│       └── Search360Tool.java   # 360搜索实现
├── src/test/java/
│   ├── Search360ToolTest.java  # 测试类
│   └── cn/xjbpm/rule/plugin/build/
│       └── PluginPackager.java # Java 打包工具
├── test-cases/
│   └── case1_basic.json     # 测试用例
└── pom.xml                  # Maven 配置
```

## 快速开始

### 1. 本地测试

```bash
# Linux/Mac
./run-test.sh

# Windows
run-test.bat
```

### 2. 打包上传

**使用 Java 打包工具（跨平台）：**

```bash
# 编译打包工具
javac -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java

# 运行打包
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager .
```

**或使用 Maven：**

```bash
mvn test-compile exec:java -Dexec.mainClass="cn.xjbpm.rule.plugin.build.PluginPackager" -Dexec.args="."
```

生成的 `360-search-plugin.zip` 文件可以通过 Web UI 上传到系统。

## 工具说明

### 360_search

- **描述**: 使用 360 搜索搜索互联网内容，自动解析为结构化数据
- **参数**:
  - `query` (string, 必填): 搜索关键词
  - `count` (integer, 可选): 返回结果数量，默认 5
- **返回**: 结构化搜索结果列表，每项包含：
  - `title`: 结果标题
  - `url`: 结果真实 URL（优先取 data-mdurl，回退 href）
  - `summary`: 结果摘要（可选）
- **广告过滤**: 自动识别并过滤 360 搜索中的广告和推广内容（res-medi、spread 等标记）

## 开发指南

### 添加新工具

1. 在 `src/main/java/` 创建新的 Java 类，实现 `PluginTool` 接口
2. 在 `tools/` 目录创建对应的工具定义 JSON
3. 在 `test-cases/` 目录创建测试用例
4. 更新 `plugin.json` 的 `tools` 数组
5. 更新打包脚本，包含新文件

### 类名规则

工具名 `360_search` → 类名 `Search360Tool`（数字开头时保留，下划线转驼峰）

## 注意事项

- 使用原生正则解析 HTML，无需额外依赖（如 Jsoup）
- 自动过滤广告和推广内容，仅返回自然搜索结果
- 360 搜索无需 API Key，直接调用即可
- 打包时会自动排除 `PluginTool` 接口副本
