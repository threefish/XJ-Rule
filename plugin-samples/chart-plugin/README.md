# 图表插件（chart）

免密钥图表插件，单工具 `render_chart`。把 labels/datasets 转成 Chart.js v4 配置，再由 [QuickChart](https://quickchart.io/) 渲染成图片。

- 渲染地址：`https://quickchart.io/chart`（`version=4`，支持 png/svg）
- 依赖：仅 JDK 21，不依赖宿主 Jackson
- 返回值中的 `imageUrl` 会被宿主自动下载并注册为当前会话附件（可通过 `fileId`、`fileIds`、`fileAttachments` 使用）
- 插件本身不发 HTTP 请求，只拼 URL，执行耗时通常在 10ms 以内

## 1. 工具参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `type` | string | 否 | `bar`（默认）、`line`、`area`、`pie`、`doughnut`、`radar`、`polarArea`、`scatter`、`bubble`、`horizontalBar`、`stackedBar` |
| `title` | string | 否 | 图表标题，同时用作图片文件名 |
| `labels` | string[] | 否 | 分类/X 轴标签；`scatter`、`bubble` 可省略 |
| `datasets` | object[] | 否 | 每项必须包含非空 `data`；可带 `label`、`backgroundColor`、`borderColor`、`fill`、`tension` 等 Chart.js 数据集属性 |
| `width` / `height` | integer | 否 | 图片尺寸 200-2000，默认 800×450 |
| `background` | string | 否 | 背景色，默认 `white`，支持 `transparent`、`#ffffff` |
| `legend` | boolean | 否 | 是否显示图例，默认 true |
| `x_title` / `y_title` | string | 否 | 坐标轴标题 |
| `options` | object | 否 | 与自动生成的 Chart.js options 深度合并 |
| `config` | object | 否 | 完整 Chart.js 配置；传入后忽略 `type`/`labels`/`datasets`/`title`/`legend`/`x_title`/`y_title` |
| `format` | string | 否 | `png`（默认）或 `svg` |

约束：最多 20 组数据集、5000 个数据点，最终 URL 长度上限 15000 字符（Chart.js 配置过大时会直接报错，提示精简数据）。

调用示例：

```json
{
  "type": "bar",
  "title": "2026 年月度销量",
  "labels": ["一月", "二月", "三月", "四月"],
  "datasets": [{"label": "销量（件）", "data": [120, 190, 150, 240], "backgroundColor": "#4e79a7"}],
  "y_title": "件"
}
```

```json
{
  "type": "doughnut",
  "title": "各渠道占比",
  "labels": ["官网", "电商", "线下", "其他"],
  "datasets": [{"data": [45, 30, 15, 10]}],
  "width": 600,
  "height": 400
}
```

## 2. 返回结果

```json
{
  "success": true,
  "chartType": "bar",
  "title": "2026 年月度销量",
  "width": 800,
  "height": 450,
  "format": "png",
  "imageUrl": "https://quickchart.io/chart?w=800&h=450&bkg=white&f=png&version=4&devicePixelRatio=1&c=...",
  "source": "QuickChart"
}
```

宿主拿到 `imageUrl` 后会下载图片并追加 `fileId`、`fileIds`、`fileAttachments`。会话中可直接展示该附件，无需再次联网。

## 3. 打包上传

ZIP 结构（根目录必须是 `plugin.json`）：

```
plugin.json
tools/render_chart.json
src/main/java/cn/xjbpm/rule/plugin/chart/RenderChartTool.java
test-cases/render_chart.json
```

排除 `src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java`（宿主已提供接口）。

## 4. 使用注意

- QuickChart 公共实例有频率与体积限制，大批量图表建议自建实例后替换 `CHART_URL`。
- 中文标签会做 URL 编码，URL 长度按编码后计算；标签较多时优先缩短标题或减少标签。
- 图片是外链生成，若客户端无法访问 QuickChart，则只能拿到 URL 而无法显示图片。
