# 节假日与工作日插件（holiday）

免密钥插件，两个工具：

| 工具 | 用途 |
| --- | --- |
| `check_workday` | 判断某天/连续多天是否上班，自动处理周末、法定节假日、调休补班 |
| `get_holiday_calendar` | 按年返回放假安排（节日、起止日期、补班日）和下一个假期 |

- 数据源：[NateScarlet/holiday-cn](https://github.com/NateScarlet/holiday-cn)，按国务院办公厅公告整理
- 默认地址：`https://cdn.jsdelivr.net/gh/NateScarlet/holiday-cn@master`，失败自动回退 GitHub Raw
- 缓存：进程内按「地址 + 年份」缓存 12 小时，worker 常驻时不会每次调用都拉数据
- 依赖：仅 JDK 21

## 1. 为什么不用普通周末规则

中国调休会让**周六上班、工作日放假**（如 2026-10-10 是周六但需上班，2026-10-01 是周四但放假）。
因此本插件只认官方公告数据：**该年份数据缺失时 `check_workday` 直接报错，不做日历推断**，避免给出错误的「是否上班」结论。

- 查询年份尚未公布（通常上一年 11 月前后发布）→ 报错并说明原因；
- `get_holiday_calendar` 则返回 `published: false` 的软结果，便于流程继续。

## 2. 工具参数

### check_workday

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `date` | string | 否 | 起始日期 `yyyy-MM-dd`，默认今天（北京时间） |
| `days` | integer | 否 | 连续天数 1-31，默认 1 |

### get_holiday_calendar

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `year` | integer | 否 | 年份 2007-2100，默认当前年份 |

## 3. 返回示例

`check_workday`（`{"date": "2026-10-10", "days": 2}`）：

```json
{
  "success": true,
  "start": "2026-10-10",
  "end": "2026-10-11",
  "today": "2026-10-26",
  "timezone": "Asia/Shanghai",
  "days": [
    {"date": "2026-10-10", "dayOfWeek": "周六", "workday": true, "type": "调休上班", "name": "国庆节"},
    {"date": "2026-10-11", "dayOfWeek": "周日", "workday": false, "type": "周末"}
  ],
  "summary": {"workdays": 1, "restDays": 1},
  "source": "NateScarlet/holiday-cn（国务院办公厅放假安排）"
}
```

`get_holiday_calendar`：

```json
{
  "success": true,
  "year": 2026,
  "published": true,
  "totalRestDays": 33,
  "totalMakeupWorkdays": 6,
  "holidays": [
    {
      "name": "国庆节",
      "startDate": "2026-10-01",
      "endDate": "2026-10-10",
      "restDays": 7,
      "offDays": ["2026-10-01", "2026-10-02", "2026-10-03", "2026-10-04",
                  "2026-10-05", "2026-10-06", "2026-10-07"],
      "makeupWorkdays": ["2026-09-20", "2026-10-10"]
    }
  ],
  "nextHoliday": {"name": "元旦", "startDate": "2027-01-01", "endDate": "2027-01-03",
                  "ongoing": false, "daysUntil": 67, "year": 2027},
  "papers": ["https://www.gov.cn/zhengce/zhengceku/202511/content_7047091.htm"]
}
```

`nextHoliday` 只在假期仍未来临时返回；当年假期已全部过去时会顺带查下一年，下一年数据未发布则省略该字段。

## 4. 配置（可选）

`dataBaseUrl`：holiday-cn 年度 JSON 目录，内网部署时可改为自建镜像，路径结构与官方一致（`{年}.json`）。
留空使用默认的 jsDelivr 地址。

## 5. 打包上传

```
plugin.json
tools/check_workday.json
tools/get_holiday_calendar.json
src/main/java/cn/xjbpm/rule/plugin/holiday/CheckWorkdayTool.java
src/main/java/cn/xjbpm/rule/plugin/holiday/GetHolidayCalendarTool.java
test-cases/*.json
```

```bash
javac -encoding UTF-8 -d target/test-classes src/test/java/cn/xjbpm/rule/plugin/build/PluginPackager.java && \
java -cp target/test-classes cn.xjbpm.rule.plugin.build.PluginPackager
```
