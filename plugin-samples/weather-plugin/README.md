# 天气插件（weather）

免密钥天气插件，单工具 `get_weather`。数据来自 [Open-Meteo](https://open-meteo.com/)，无需注册、无需 API Key。

- 地理编码：`https://geocoding-api.open-meteo.com/v1/search`
- 天气预报：`https://api.open-meteo.com/v1/forecast`
- 空气质量：`https://air-quality-api.open-meteo.com/v1/air-quality`
- 依赖：仅 JDK 21（`java.net.http.HttpClient`），不依赖宿主 Jackson
- 网络超时：连接与单请求均 8s；超时/连接异常自动重试 1 次（退避 300ms）
- 整体预算 24s：地理编码 → 天气预报 → 可选空气质量共用该预算，剩余不足 4s 时跳过空气质量并在结果中说明，保证不触发宿主 30s 插件超时
- 失败提示：错误信息包含失败接口（地理编码/天气预报/空气质量）与主机名，例如 `天气预报失败（api.open-meteo.com）：连接超时，已重试 1 次`

## 1. 工具参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `location` | string | 否 | 城市名（中英文）或 `纬度,经度`；与经纬度参数二选一 |
| `latitude` | number | 否 | 纬度，需与 `longitude` 同时提供 |
| `longitude` | number | 否 | 经度，需与 `latitude` 同时提供 |
| `days` | integer | 否 | 预报天数 1-16，默认 3 |
| `language` | string | 否 | `zh`（默认）或 `en` |
| `include_air_quality` | boolean | 否 | 是否返回 PM2.5、PM10、US AQI 等，默认 false |

调用示例：

```json
{"location": "北京", "days": 3, "include_air_quality": true}
```

```json
{"latitude": 31.2304, "longitude": 121.4737, "days": 1}
```

## 2. 返回结果

```json
{
  "success": true,
  "location": {
    "name": "北京",
    "admin1": "北京市",
    "country": "中国",
    "timezone": "Asia/Shanghai",
    "latitude": 39.9075,
    "longitude": 116.39723,
    "displayName": "北京 · 北京市 · 中国"
  },
  "current": {
    "time": "2026-10-23T20:15",
    "temperature": 11.7,
    "apparentTemperature": 10.4,
    "humidity": 74,
    "weather": "晴",
    "weatherCode": 0,
    "windSpeed": 3.9,
    "windDirectionText": "北",
    "isDay": false
  },
  "daily": [
    {
      "date": "2026-10-23",
      "weather": "阴",
      "temperatureMax": 15.6,
      "temperatureMin": 7.1,
      "precipitationProbability": 8,
      "sunrise": "2026-10-23T06:31",
      "sunset": "2026-10-23T17:26",
      "uvIndexMax": 3.1
    }
  ],
  "units": {"temperature": "°C", "humidity": "%", "windSpeed": "km/h"},
  "airQuality": {"pm25": 206.8, "usAqi": 177, "usAqiLevel": "中度污染"},
  "source": "Open-Meteo"
}
```

天气码采用 WMO Weather interpretation codes，插件已转换为中英文描述。

## 3. 打包上传

ZIP 结构（根目录必须是 `plugin.json`）：

```
plugin.json
tools/get_weather.json
src/main/java/cn/xjbpm/rule/plugin/weather/WeatherTool.java
test-cases/get_weather.json
```

排除 `src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java`（宿主已提供接口）。
上传后在插件管理页执行“测试全部”，`test-cases/get_weather.json` 中三个用例均会真实联网执行。
