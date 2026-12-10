# 高德地图插件（amap）

高德开放平台 Web 服务封装，三个工具：

| 工具 | 用途 |
| --- | --- |
| `amap_geocode` | 地址 ↔ 坐标（正/逆地理编码） |
| `amap_search_poi` | POI 关键字搜索、周边搜索 |
| `amap_plan_route` | 驾车 / 步行 / 骑行 / 公交路径规划 |

- 依赖：仅 JDK 21（`java.net.http.HttpClient`），不依赖宿主 Jackson
- 网络超时：连接 8s / 单请求 12s
- 坐标系：**GCJ-02**（高德/腾讯系）。与 GPS 的 WGS-84 直接混用会产生数百米偏移；百度系 BD-09 需先转换

## 1. 配置

1. 到 [高德开放平台控制台](https://console.amap.com/dev/key/app) 创建应用，添加 Key；
2. **服务平台必须选「Web服务」**（不是 JS API / Android / iOS），否则调用会返回 `10009`；
3. 在「插件管理 > 高德地图 > 配置」里填入该 Key（加密保存、不回显）；
4. 可选填 `defaultCity`：工具未传 `city` 时使用。

> 不支持数字签名（`sig`）。如果 Key 开启了「数字签名」，请关闭或另建一个不签名的 Key。

## 2. 工具参数

### amap_geocode

| 参数 | 说明 |
| --- | --- |
| `address` | 结构化地址；与 `location` 二选一 |
| `location` | `"经度,纬度"`；与 `address` 二选一，走逆地理编码 |
| `city` | 城市名/citycode，仅正地理编码时生效 |
| `radius` | 逆地理编码半径 0-3000 米，默认 1000 |

### amap_search_poi

| 参数 | 说明 |
| --- | --- |
| `keywords` | 必填，如「充电桩」 |
| `city` | 城市名/citycode，缺省用 `defaultCity` |
| `location` | 传入后切换为周边搜索（按距离排序） |
| `radius` | 周边搜索半径 1-50000 米，默认 3000 |
| `types` | POI 分类码/分类名，多个用 `\|` 分隔 |
| `page` / `page_size` | 页码 1-100 / 每页 1-25 |

### amap_plan_route

| 参数 | 说明 |
| --- | --- |
| `mode` | `driving`（默认）/ `walking` / `bicycling` / `transit` |
| `origin` / `destination` | 必填，`"经度,纬度"` |
| `city` | `transit` 模式必填 |
| `strategy` | 路线策略编号，见高德文档 |
| `include_steps` | 是否返回逐段导航（最多 20 条），默认 false |

## 3. 返回示例

```json
{
  "success": true,
  "mode": "driving",
  "origin": "116.481488,39.990464",
  "destination": "116.597416,40.074837",
  "best": {
    "distanceMeters": 27631,
    "durationSeconds": 2411,
    "durationText": "40分钟",
    "tolls": 0,
    "taxiCost": 92,
    "trafficLights": 11,
    "roads": ["建国门外大街", "东三环中路", "..."],
    "stepCount": 24
  },
  "options": ["..."],
  "coordinateSystem": "GCJ-02",
  "source": "高德地图 Web 服务"
}
```

公交模式的 `best.segments` 是换乘摘要，例如：
`["步行 320 米", "地铁10号线 国贸 → 三元桥", "首都机场线 三元桥 → 2号航站楼"]`。

## 4. 常见错误

| infocode | 含义 | 处理 |
| --- | --- | --- |
| `10001` | Key 无效 | 检查配置里的 apiKey |
| `10009` | Key 与服务平台不匹配 | 改用「Web服务」类型 Key |
| `10003` / `10044` | 日调用量超限 | 次日重试或提升配额 |
| `10019` / `10021` | 并发/QPS 超限 | 稍后重试 |
| `10010` | IP 访问受限 | 检查 Key 的 IP 白名单 |

插件会把这些错误转成中文提示抛出，不会把 Key 写进错误信息。

## 5. 打包上传

```
plugin.json
tools/amap_geocode.json
tools/amap_search_poi.json
tools/amap_plan_route.json
src/main/java/cn/xjbpm/rule/plugin/amap/*.java
test-cases/*.json
```

```bash
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

`test-cases` 中的用例需要**已配置有效 Key** 才能通过（未配置时会返回配置缺失提示）。
