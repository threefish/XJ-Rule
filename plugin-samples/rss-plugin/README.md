# RSS 订阅插件（rss）

免密钥订阅源读取插件，单工具 `fetch_feed`。仅依赖 JDK 21，不依赖宿主或第三方库。

- 支持格式：RSS 2.0、Atom 1.0、RSS 1.0（RDF）
- 数据源：调用方传入的任意公开订阅源地址
- 网络超时：连接 8s / 单请求 15s，响应体上限 5MB

## 1. 工具参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `url` | string | 是 | 订阅源地址，`http://` 或 `https://` |
| `limit` | integer | 否 | 返回条数 1-50，默认 10 |
| `since_hours` | integer | 否 | 仅返回最近 N 小时（1-720）的条目 |
| `include_content` | boolean | 否 | 是否返回正文（纯文本，最多 4000 字），默认 false |

```json
{"url": "https://www.36kr.com/feed", "limit": 5, "since_hours": 24}
```

## 2. 返回结果

```json
{
  "success": true,
  "feed": {
    "type": "rss",
    "title": "36氪",
    "link": "http://36kr.com",
    "description": "36氪",
    "updatedAt": "2026-10-26T02:42:00Z"
  },
  "totalItems": 30,
  "count": 5,
  "items": [
    {
      "title": "具身智能狂潮背后的国资们",
      "link": "https://36kr.com/p/4036882782573449?f=rss",
      "publishedAt": "2026-10-26T02:42:00Z",
      "publishedRaw": "2026-10-26 10:42:00  +0800",
      "author": "黄楠",
      "categories": [],
      "summary": "作者｜黄楠 采访 | 黄楠 邱晓芬 ..."
    }
  ],
  "source": "https://www.36kr.com/feed",
  "fetchedAt": "2026-10-26T03:00:00Z"
}
```

- 时间是 ISO-8601 UTC（`publishedAt`），无法解析时只保留原文（`publishedRaw`）并仍返回该条目；
- 摘要与正文都做了 HTML 转纯文本，实体（`&nbsp;`、`&#x...;`）已解码。

## 3. 安全限制

- **SSRF 防护**：只允许 http/https，且解析后的地址不能是回环、内网、链路本地、组播、CGNAT（100.64/10）或 IPv6 ULA 地址；
- **XXE 防护**：解析器禁用 DOCTYPE、外部实体与外部 DTD，`XInclude` 关闭；
- **体积限制**：响应体超过 5MB 直接中止；XML 结构不合法时返回开头 160 字符便于排查。

## 4. 打包上传

```
plugin.json
tools/fetch_feed.json
src/main/java/cn/xjbpm/rule/plugin/rss/FetchFeedTool.java
test-cases/fetch_feed_rss.json
test-cases/fetch_feed_atom.json
test-cases/fetch_feed_recent.json
```

打包（在本目录执行）：

```bash
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```

`test-cases` 中的用例会真实联网，上传后在插件管理页点「测试全部」即可验证。
