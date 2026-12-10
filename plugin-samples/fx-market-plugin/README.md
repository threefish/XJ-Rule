# 汇率与行情插件（fx-market）

免密钥插件，包含两个工具：

- `get_exchange_rate`：实时汇率与金额换算
- `get_stock_quote`：A 股 / 港股 / 美股 / 指数实时行情

## 1. 数据源

| 工具 | 主数据源 | 兜底 | 说明 |
| --- | --- | --- | --- |
| `get_exchange_rate` | `https://open.er-api.com/v6/latest/{BASE}` | `https://api.frankfurter.dev/v1/latest` | 主接口支持 150+ 币种；兜底接口为欧洲央行汇率，币种较少 |
| `get_stock_quote` | `https://qt.gtimg.cn/q=` | 无 | 腾讯行情，响应为 GBK 编码 |

均无需 API Key。网络超时：连接 8s / 单请求 12s。

## 2. 汇率工具

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `base` | string | 否 | 基础币种，默认 `USD`；`RMB` 自动归一化为 `CNY` |
| `symbols` | string | 否 | 目标币种，逗号分隔；不传返回全部币种 |
| `amount` | number | 否 | 换算金额，默认 1 |

```json
{"base": "USD", "symbols": "CNY,EUR,JPY", "amount": 100}
```

返回同时包含 `rates`（1 单位基础币种可兑换数量）和 `converted`（按 `amount` 换算后的金额）。
请求的币种在数据源缺失时放入 `missing` 数组。

## 3. 股票行情工具

`symbols` 支持以下写法，可逗号分隔一次查询多只（最多 20 只）：

| 写法 | 识别结果 |
| --- | --- |
| `600519`、`000001`、`430047` | `sh600519`、`sz000001`、`bj430047` |
| `600519.SH` / `600519.SS`、`000001.SZ` | 按后缀识别市场 |
| `00700`、`700`、`0700.HK` | `hk00700` |
| `AAPL`、`AAPL.US`、`usAAPL` | 美股 |
| `sh000001`、`sz399001` | 指数 |

```json
{"symbols": "600519,000001,00700,AAPL,sh000001"}
```

每只股票返回：`name`、`code`、`market`、`currency`、`price`、`change`、`changePercent`、
`open`、`previousClose`、`high`、`low`、`volume`、`amount`、`quoteTime`，以及可用的
`turnoverRate`、`pe`、`pb`、`amplitude`、`marketCap`。

单位约定：

- A 股 `volume` 已由“手”换算为股，同时保留 `volumeLots`；`amount` 已由“万元”换算为元
- 港股 / 美股 `volume` 为股，`amount` 为对应币种原值
- `marketCap` 统一为对应币种的元/港元/美元

部分代码无数据时放入 `failed` 数组，不影响其他代码返回；全部失败时工具报错并提示代码格式。

## 4. 打包上传

ZIP 结构（根目录必须是 `plugin.json`）：

```
plugin.json
tools/get_exchange_rate.json
tools/get_stock_quote.json
src/main/java/cn/xjbpm/rule/plugin/fx/ExchangeRateTool.java
src/main/java/cn/xjbpm/rule/plugin/fx/StockQuoteTool.java
test-cases/get_exchange_rate.json
test-cases/get_stock_quote.json
```

排除 `src/main/java/cn/xjbpm/rule/plugin/api/PluginTool.java`。测试用例文件名与工具名一致，
插件管理页“测试全部”会按工具名匹配并执行。
