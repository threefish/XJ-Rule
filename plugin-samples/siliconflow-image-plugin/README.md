# 文生图插件（siliconflow-image）

基于硅基流动 SiliconFlow 图像生成接口的文生图插件，单工具 `generate_image`，把文字描述转成图片 URL。

- 接口：`POST https://api.siliconflow.cn/v1/images/generations`
- 鉴权：`Authorization: Bearer <API Key>`
- 文档：https://api-docs.siliconflow.cn/docs/api/images-generations-post
- 模型：固定 `Kwai-Kolors/Kolors`（SiliconFlow 免费档位，实测端到端 4-6 秒）

## 1. 配置 API Key（使用前必做）

`plugin.json` 里声明了配置 schema，宿主会在执行前调用 `configure(config)` 注入：

```json
"config": {
  "title": "SiliconFlow 配置",
  "properties": {
    "apiKey":   { "type": "string", "title": "API Key", "secret": true, "required": true },
    "baseUrl":  { "type": "string", "title": "接口地址",
                  "default": "https://api.siliconflow.cn/v1/images/generations" }
  },
  "required": ["apiKey"]
}
```

**方式一：插件管理页填写（推荐）**

上传插件后进入「AI 集成 > 插件管理 > 详情 > 配置」，填入 `apiKey` 保存即可。值加密落库（AES/GCM），
不回显、不进入工具 schema、不进入导出包；保存后立即生效，无需重启或重新编译插件。

**方式二：环境变量（本地调试）**

给后端进程设置 `SILICONFLOW_API_KEY=sk-你的密钥` 后重启后端，再以 `configure(Map.of())` 方式运行。

优先级：`configure` 注入的配置 > 环境变量 > 代码默认值。schema 中 `required` 的 `apiKey` 未配置时，
宿主会直接阻止执行并提示「插件 siliconflow-image 缺少必填配置: apiKey」。

> 不要把密钥做成工具参数：参数会进入 LLM 上下文与调用日志，`properties` 也没有隐藏能力。
> 也不要把密钥写进源码或 `plugin.json`——导出 ZIP 会带上源码，schema 会原样进入导出包。

## 2. 工具参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `prompt` | string | 是 | 图片描述，中英文皆可 |
| `negative_prompt` | string | 否 | 负向提示词 |
| `image_size` | string | 否 | 只能是 `1024x1024`、`960x1280`、`768x1024`、`720x1440`、`720x1280`（大小写与空格会归一化）；传其它值直接报参数错并列出可用尺寸。不传则用模型默认尺寸 |
| `num_inference_steps` | integer | 否 | 1-100，默认 20 |
| `guidance_scale` | number | 否 | 最大 20，默认 7.5 |
| `seed` | integer | 否 | -1 到 9999999999，固定可复现 |

**没有 `model` 参数**：模型写死在源码常量里，即使调用方（或 LLM）传了 `model` 也会被忽略，
避免误选计费模型产生费用。已加联网用例断言这一点。

同理去掉了 Qwen 专属的 `cfg` 参数。可选参数只在传入时才提交给接口，避免与模型不匹配导致 400。

**换模型**：改 `GenerateImageTool.MODEL` 常量，并同步调整 `SUPPORTED_IMAGE_SIZES`（两者耦合），
然后重新打包上传、重跑 `test-cases/`。

## 3. 返回结果

```json
{
  "success": true,
  "model": "Kwai-Kolors/Kolors",
  "prompt": "一座海中的小岛，清晨薄雾",
  "imageUrl": "https://s3.siliconflow.cn/temporary/....png?X-Amz-...",
  "seed": 1563464221,
  "inferenceSeconds": 3.048,
  "elapsedMillis": 4002
}
```

只返回图片 URL，不返回 base64——大段 base64 会撑爆模型上下文。生成多张时才会附带 `imageUrls` 数组。

实测数据（2026-10-21，`Kwai-Kolors/Kolors` 真实出图，四个用例全通过）：

| 用例 | 参数 | 推理耗时 | 端到端 |
| --- | --- | --- | --- |
| 基础 | 仅 `prompt` | 3.0s | 4.0s |
| 竖版人像 | `720x1280` + `negative_prompt` + `steps=30` + `seed` | 3.8s | 4.7s |
| 方形风景 | `1024x1024` + `guidance_scale=7.5` + `steps=25` | 3.6s | 4.5s |
| 竖版特写 | `960x1280` + `guidance_scale=10` + `steps=40` | 5.0s | 6.0s |

两点要注意：

- **返回的是预签名 URL，Kolors 只有 1 小时有效期**（`X-Amz-Expires=3600`），需要长期留存必须尽快下载归档。
- 走 MCP 通道调用时宿主有 30 秒硬超时。Kolors 4-6 秒余量充足，但把 `num_inference_steps` 拉满或换回计费慢模型（Qwen-Image 实测 20-27 秒）就会擦边失败。

失败时抛异常，异常信息带 HTTP 状态码、服务端 `message`/`code` 与处置建议（401 密钥无效、402 余额不足、429 限流、400 参数与模型不匹配、5xx 服务异常）。

## 4. 本地测试

```bash
cd rule-engine/plugin-samples/siliconflow-image-plugin

# 1) 编译（与宿主一致：只编译 PluginTool 接口 + 工具类）
javac -encoding UTF-8 -d target/classes \
  src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java \
  src/main/java/cn/xjbpm/rule/plugin/siliconflow/GenerateImageTool.java

# 2) 编译测试
javac -encoding UTF-8 -cp target/classes -d target/test-classes \
  src/test/java/cn/xjbpm/rule/plugin/siliconflow/GenerateImageToolTest.java

# 3) 运行
java -Dstdout.encoding=UTF-8 -cp "target/classes;target/test-classes" \
  cn.xjbpm.rule.plugin.siliconflow.GenerateImageToolTest
```

测试分两段：离线自检（参数校验、JSON 读写）不需要密钥；联网用例读取 `test-cases/*.json` 真实出图，
检测到环境变量 `SILICONFLOW_API_KEY` 时执行，否则自动跳过。测试入口会先调用 `configure(Map.of())`，
模拟宿主注入了空配置，因此实际读取的是环境变量。

## 5. 打包上传

```bash
javac -encoding UTF-8 -d target/test-classes \
  src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

生成 `siliconflow-image.zip`，在前端「AI 集成 > 插件管理」上传。

## 6. 实现约定

- 只用 JDK：HTTP 用 `java.net.http.HttpClient`，JSON 用内嵌类 `GenerateImageTool.Json`。宿主编译插件取的是 `System.getProperty("java.class.path")`，以 fat jar 方式启动时第三方库不一定解析得到，纯 JDK 最稳。
- 工具类必须是**单个源文件**：宿主 `PluginLoader.parseZip` 只把与 `className` 同名的那个 `.java` 送进编译，同包辅助类会被丢弃导致「找不到符号」，所以 JSON 读写以内嵌类形式写在工具类里（`Skill.md` 里「辅助类」一节的说法与宿主实现不符）。
- 请求超时 120s（文生图是慢接口），连接超时 15s。走 MCP 通道调用时宿主另有 30s 硬超时；聊天里的 ReAct 工具调用无此限制。
- 模型与尺寸列表耦合：`MODEL` 与 `SUPPORTED_IMAGE_SIZES` 必须一起改，否则新模型的合法尺寸会被本地校验拦掉。
