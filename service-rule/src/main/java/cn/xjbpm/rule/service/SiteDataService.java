/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.vo.SiteDataVO;
import cn.hutool.http.useragent.UserAgent;
import cn.hutool.http.useragent.UserAgentUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.constant.TimeFormats;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 站点表单数据的写入与统计（低频、小体量，全部落在站点自己的 sqlite 文件里）
 * <p>
 * 只有一种对外形状：定义里声明过的字段才进库，统计只能按定义里的字段名或固定的来源列分组。
 * 来源列（IP/UA/设备/浏览器/系统/Referer）由服务端从请求头取，不是访客自填的数据。
 * 拼进 SQL 的片段全部来自固定映射表或经过白名单校验的字段名，值一律参数绑定，
 * 因此不存在"AI 或访客给一段 SQL 就能执行"的路径，也不给模型暴露任何裸 SQL 接口。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteDataService {

    /** created_at 固定 yyyy-MM-dd HH:mm:ss，长度对齐才能直接按字典序比较时间 */
    private static final Pattern TIME_INPUT = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}(:\\d{2})?)?$");
    private static final DateTimeFormatter TS = TimeFormats.DATE_TIME_FORMATTER;
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyyMMddHH");
    private static final int MAX_PAGE_SIZE = 200;
    private static final int DEFAULT_BUCKET_LIMIT = 200;
    private static final int MAX_FILTERS = 10;

    /** 时间分桶表达式：只允许这几种，其他一律按字段名走白名单 */
    private static final Map<String, String> TIME_BUCKETS = Map.of(
            "hour", "substr(created_at,1,13)",
            "day", "substr(created_at,1,10)",
            "week", "strftime('%Y-W%W',created_at)",
            "month", "substr(created_at,1,7)");

    /**
     * 来源列：闭集，分组和过滤都只认这几个名字，命不中就不进 SQL。
     * 表单里如果有同名字段，以表单字段为准（那是站点作者有意收集的数据）
     */
    private static final Set<String> META_COLUMNS = Set.of("ip", "ua", "device", "browser", "os", "referer");

    /** 报错文案里给模型的固定提示，顺序写死而不是拼 Set（拼出来的顺序每次可能不同） */
    private static final String META_HINT = "(ip/ua/device/browser/os/referer)";

    /** 爬虫/脚本特征。只用来把设备粗分成 bot，不做拦截——拦截靠蜜罐和限流 */
    private static final Pattern BOT_UA = Pattern.compile(
            "(bot|spider|crawl|scrapy|selenium|headless|phantomjs|python-requests|okhttp|curl/|wget/|go-http|java/)",
            Pattern.CASE_INSENSITIVE);

    private static final int MAX_UA_LENGTH = 512;
    private static final int MAX_REFERER_LENGTH = 512;

    /**
     * 按小时桶计数的内存限流。键里带小时，跨小时自然归零，定时清掉过期桶；
     * 单实例够用，多实例部署时这只是近似上限，不该假装是全局配额
     */
    private final Map<String, AtomicLong> windows = new ConcurrentHashMap<>();
    private final AtomicLong lastSweep = new AtomicLong(0L);

    private final SiteProperties siteProperties;
    private final SiteFormService siteFormService;
    private final SiteDbService siteDbService;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final ObjectMapper objectMapper;

    /**
     * 访客提交：蜜罐静默丢弃 → 限流 → 行数与体积配额 → 校验载荷 → 落库。
     * 配额检查与写入共用同一条连接（每站点池大小为 1），所以不会被并发提交穿透
     */
    public SiteDataVO.SubmitResult submit(SiteEntity site, String formKey, Map<String, Object> raw,
                                          SiteDataVO.ClientInfo client) {
        SiteDataVO.FormDef form = siteFormService.findForm(site, formKey);
        if (form == null) {
            throw new IllegalArgumentException("表单不存在: " + formKey);
        }
        String remoteIp = client == null ? null : client.getIp();
        String visitor = visitorTag(remoteIp, site.getSiteKey());

        // 蜜罐：正常用户看不见这个字段，机器人填了就直接回成功但不入库，让它以为攻破了
        if (StringUtils.hasText(form.getHoneypot()) && isFilled(raw.get(form.getHoneypot()))) {
            log.info("站点提交命中蜜罐，静默丢弃: siteKey={}, formKey={}, visitor={}",
                    site.getSiteKey(), form.getKey(), visitor);
            return result(null);
        }

        Map<String, Object> payload = siteFormService.sanitize(form, raw);
        int perIp = form.getPerIpPerHour() == null ? siteProperties.getSubmitPerHourPerIp() : form.getPerIpPerHour();
        requireQuota("ip:" + site.getSiteKey() + ":" + form.getKey() + ":" + visitor, perIp,
                "提交过于频繁，请稍后再试");
        requireQuota("site:" + site.getSiteKey(), siteProperties.getSubmitPerHourPerSite(),
                "该站点提交流量已达本小时上限");

        int maxRows = form.getMaxRows() == null ? siteProperties.getMaxRowsPerForm() : form.getMaxRows();
        long dbLimit = siteProperties.getMaxDbSizeMb() * 1024L * 1024L;
        Origin origin = origin(client);
        try (Connection connection = siteDbService.connection(site.getSiteKey())) {
            long rows = countForm(connection, form.getKey());
            if (rows >= maxRows) {
                throw new IllegalArgumentException("该表单已收满 " + maxRows + " 条，暂不再接收");
            }
            if (siteDbService.dbSizeBytes(site.getSiteKey()) >= dbLimit) {
                throw new IllegalArgumentException("该站点数据量已达上限 " + siteProperties.getMaxDbSizeMb() + "MB");
            }
            long id = insert(connection, form.getKey(), payload, visitor, origin);
            log.info("站点表单落库: siteKey={}, formKey={}, id={}, fields={}, visitor={}, device={}, browser={}, ip={}",
                    site.getSiteKey(), form.getKey(), id, payload.size(), visitor,
                    origin.device(), origin.browser(), origin.ip());
            return result(id);
        } catch (SQLException e) {
            throw new IllegalStateException("站点数据写入失败: " + e.getMessage(), e);
        }
    }

    /**
     * 提交成功的对外形状。id 为 null 表示蜜罐命中，访客侧看不出差别
     */
    private SiteDataVO.SubmitResult result(Long id) {
        SiteDataVO.SubmitResult result = new SiteDataVO.SubmitResult();
        result.setOk(true);
        result.setId(id);
        result.setMessage("已收到");
        return result;
    }

    /**
     * 分页查记录，倒序（最新在前）
     */
    public PageVO<SiteDataVO.RecordItem> records(SiteEntity site, SiteDataVO.RecordQuery query, Pageable pageable) {
        SiteDataVO.FormDef form = requireForm(site, query.getFormKey());
        Where where = new Where();
        where.sql.append("form_key=?");
        where.params.add(form.getKey());
        applyRange(where, query.getStart(), query.getEnd());
        applyFilters(where, form, query.getFilters());

        int pageNumber = Math.max(pageable.getPageNumber(), 0);
        int size = Math.min(Math.max(pageable.getPageSize(), 1), MAX_PAGE_SIZE);
        long offset = (long) pageNumber * size;
        List<SiteDataVO.RecordItem> rows = new ArrayList<>();
        long total;
        try (Connection connection = siteDbService.connection(site.getSiteKey())) {
            total = queryLong(connection, "SELECT COUNT(*) FROM site_record WHERE " + where.sql, where.params);
            String sql = "SELECT id, data, visitor, created_at, ip, ua, device, browser, os, referer "
                    + "FROM site_record WHERE " + where.sql + " ORDER BY id DESC LIMIT ? OFFSET ?";
            List<Object> pageParams = new ArrayList<>(where.params);
            pageParams.add((long) size);
            pageParams.add(offset);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, pageParams);
                try (ResultSet set = statement.executeQuery()) {
                    while (set.next()) {
                        SiteDataVO.RecordItem item = new SiteDataVO.RecordItem();
                        item.setId(set.getLong("id"));
                        item.setFormKey(form.getKey());
                        item.setData(parse(set.getString("data")));
                        item.setVisitor(set.getString("visitor"));
                        item.setCreatedAt(set.getString("created_at"));
                        item.setIp(set.getString("ip"));
                        item.setUa(set.getString("ua"));
                        item.setDevice(set.getString("device"));
                        item.setBrowser(set.getString("browser"));
                        item.setOs(set.getString("os"));
                        item.setReferer(set.getString("referer"));
                        rows.add(item);
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("站点数据查询失败: " + e.getMessage(), e);
        }
        return PageVO.of(new PageImpl<>(rows, PageRequest.of(pageNumber, size), total));
    }

    /**
     * 统计：分组维度是"时间桶"或"定义里的字段"，指标是固定枚举。
     * 这是给对话用的那个口子——模型只要会填 groupBy/metric，不需要写 SQL
     */
    public SiteDataVO.AggregateResult aggregate(SiteEntity site, SiteDataVO.AggregateRequest request) {
        SiteDataVO.FormDef form = requireForm(site, request.getFormKey());
        String groupBy = lower(request.getGroupBy(), "day");
        String metric = lower(request.getMetric(), "count");

        String groupExpr = TIME_BUCKETS.get(groupBy);
        if (groupExpr == null) {
            // 不是时间桶就必须是已声明字段或来源列：这条校验同时挡住了任意字符串进 SQL
            groupExpr = groupExprFor(form, groupBy);
        }
        String metricExpr = metricExpr(form, metric, request.getMetricField());

        Where where = new Where();
        where.sql.append("form_key=?");
        where.params.add(form.getKey());
        applyRange(where, request.getStart(), request.getEnd());
        applyFilters(where, form, request.getFilters());

        int limit = request.getLimit() == null ? DEFAULT_BUCKET_LIMIT
                : Math.min(Math.max(request.getLimit(), 1), 1000);
        SiteDataVO.AggregateResult result = new SiteDataVO.AggregateResult();
        result.setFormKey(form.getKey());
        result.setGroupBy(groupBy);
        result.setMetric(metric);
        result.setMetricField(request.getMetricField());
        try (Connection connection = siteDbService.connection(site.getSiteKey())) {
            result.setTotal(round(queryDouble(connection,
                    "SELECT " + metricExpr + " FROM site_record WHERE " + where.sql, where.params)));
            List<SiteDataVO.Bucket> buckets = new ArrayList<>();
            String sql = "SELECT " + groupExpr + " AS bucket, " + metricExpr + " AS value FROM site_record WHERE "
                    + where.sql + " GROUP BY bucket ORDER BY bucket ASC LIMIT ?";
            List<Object> params = new ArrayList<>(where.params);
            params.add((long) limit + 1L);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, params);
                try (ResultSet set = statement.executeQuery()) {
                    while (set.next() && buckets.size() < limit) {
                        buckets.add(new SiteDataVO.Bucket(set.getString("bucket"), round(set.getDouble("value"))));
                    }
                }
            }
            boolean truncated = buckets.size() >= limit;
            result.setBuckets(buckets);
            result.setGroups((long) buckets.size());
            result.setTruncated(truncated);
            log.info("站点数据统计: siteKey={}, formKey={}, groupBy={}, metric={}, buckets={}, truncated={}",
                    site.getSiteKey(), form.getKey(), groupBy, metric, buckets.size(), truncated);
        } catch (SQLException e) {
            throw new IllegalStateException("站点数据统计失败: " + e.getMessage(), e);
        }
        return result;
    }

    /**
     * 按 id 删除记录。只给管理台用：AI 工具刻意不暴露删除，
     * 采集到的数据被模型一句幻觉抹掉是最难恢复的事故
     */
    public int deleteRecords(SiteEntity site, String formKey, List<Long> ids) {
        SiteDataVO.FormDef form = requireForm(site, formKey);
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("请选择要删除的记录");
        }
        if (ids.size() > 200) {
            throw new IllegalArgumentException("一次最多删除 200 条");
        }
        StringBuilder sql = new StringBuilder("DELETE FROM site_record WHERE form_key=? AND id IN (");
        List<Object> params = new ArrayList<>();
        params.add(form.getKey());
        for (int i = 0; i < ids.size(); i++) {
            sql.append(i == 0 ? "?" : ",?");
            params.add(ids.get(i));
        }
        sql.append(')');
        try (Connection connection = siteDbService.connection(site.getSiteKey());
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bind(statement, params);
            int deleted = statement.executeUpdate();
            log.info("站点记录删除: siteKey={}, formKey={}, ids={}, deleted={}",
                    site.getSiteKey(), form.getKey(), ids.size(), deleted);
            return deleted;
        } catch (SQLException e) {
            throw new IllegalStateException("站点记录删除失败: " + e.getMessage(), e);
        }
    }

    /**
     * 面板概览：每个表单的定义 + 行数 + 库体积，一次请求拿全
     */
    public SiteDataVO.Overview overview(SiteEntity site) {
        SiteDataVO.Overview overview = new SiteDataVO.Overview();
        overview.setDataEnabled(siteProperties.isDataEnabled());
        overview.setMaxRowsPerForm(siteProperties.getMaxRowsPerForm());
        overview.setMaxDbSizeMb(siteProperties.getMaxDbSizeMb());
        overview.setDbExists(siteDbService.dbExists(site.getSiteKey()));
        overview.setDbSizeBytes(siteDbService.dbSizeBytes(site.getSiteKey()));
        List<SiteDataVO.FormDef> forms = siteFormService.forms(site);
        if (forms.isEmpty()) {
            overview.setMessage("该站点还没有 forms.json，即未开放表单收集");
            return overview;
        }
        long total = 0L;
        try (Connection connection = siteDbService.connection(site.getSiteKey())) {
            for (SiteDataVO.FormDef form : forms) {
                SiteDataVO.FormStat stat = new SiteDataVO.FormStat();
                stat.setForm(form);
                long rows = countForm(connection, form.getKey());
                stat.setRowCount(rows);
                stat.setLastCreatedAt(queryString(connection,
                        "SELECT created_at FROM site_record WHERE form_key=? ORDER BY id DESC LIMIT 1",
                        List.of(form.getKey())));
                stat.setSubmitUrl(fileAccessUrlHelper.buildSiteDataUrl(site.getSiteKey(), form.getKey()));
                stat.setSubmitPath("/d/" + site.getSiteKey() + "/" + form.getKey());
                overview.getForms().add(stat);
                total += rows;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("站点数据概览失败: " + e.getMessage(), e);
        }
        overview.setTotalRows(total);
        return overview;
    }

    private SiteDataVO.FormDef requireForm(SiteEntity site, String formKey) {
        SiteDataVO.FormDef form = siteFormService.findForm(site, formKey);
        if (form == null) {
            throw new IllegalArgumentException("表单不存在: " + formKey);
        }
        return form;
    }

    /**
     * 字段值取出来用的表达式，字段名必须先命中定义
     */
    private String jsonExtract(SiteDataVO.FormDef form, String field) {
        String name = declaredName(form, field);
        return "json_extract(data,'$." + name + "')";
    }

    /**
     * 分组维度：表单字段优先（站点作者有意收集的数据），其次才是来源列，两边都不命中直接拒绝
     */
    private String groupExprFor(SiteDataVO.FormDef form, String key) {
        if (declared(form, key)) {
            return jsonExtract(form, key);
        }
        if (META_COLUMNS.contains(key)) {
            return key;
        }
        throw new IllegalArgumentException("分组维度只能是时间桶(hour/day/week/month)、表单字段或来源列"
                + META_HINT + "：" + key);
    }

    private boolean declared(SiteDataVO.FormDef form, String field) {
        return form.getFields().stream().anyMatch(f -> f.getName().equals(field));
    }

    private String declaredName(SiteDataVO.FormDef form, String field) {
        if (!StringUtils.hasText(field)) {
            throw new IllegalArgumentException("缺少字段名");
        }
        String wanted = field.trim();
        return form.getFields().stream()
                .map(SiteDataVO.FieldDef::getName)
                .filter(wanted::equals)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("字段不在表单定义里: " + wanted));
    }

    private String metricExpr(SiteDataVO.FormDef form, String metric, String metricField) {
        return switch (metric) {
            case "count" -> "COUNT(*)";
            case "distinctip", "distinct_ip" -> "COUNT(DISTINCT COALESCE(visitor,''))";
            case "sum", "avg", "min", "max" -> {
                String value = "CAST(" + jsonExtract(form, metricField) + " AS REAL)";
                yield "sum".equals(metric) ? "COALESCE(SUM(" + value + "),0)"
                        : "avg".equals(metric) ? "AVG(" + value + ")"
                        : "min".equals(metric) ? "MIN(" + value + ")" : "MAX(" + value + ")";
            }
            default -> throw new IllegalArgumentException("统计方式不支持: " + metric
                    + "，可用 count/sum/avg/min/max/distinctIp");
        };
    }

    private long countForm(Connection connection, String formKey) throws SQLException {
        return queryLong(connection, "SELECT COUNT(*) FROM site_record WHERE form_key=?", List.of(formKey));
    }

    private long insert(Connection connection, String formKey, Map<String, Object> payload, String visitor,
                        Origin origin) throws SQLException {
        String json = writeJson(payload);
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO site_record(form_key, data, visitor, created_at, ip, ua, device, browser, os, referer) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, formKey);
            statement.setString(2, json);
            statement.setString(3, visitor);
            statement.setString(4, now());
            statement.setString(5, origin.ip());
            statement.setString(6, origin.ua());
            statement.setString(7, origin.device());
            statement.setString(8, origin.browser());
            statement.setString(9, origin.os());
            statement.setString(10, origin.referer());
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : 0L;
            }
        }
    }

    /**
     * 一条记录附带的来源信息。IP/UA/Referer 都取自请求头，长度先截断再入库：
     * 公开接口传什么过来都不能原样信其长度
     */
    private Origin origin(SiteDataVO.ClientInfo client) {
        String ip = cut(client == null ? null : client.getIp(), 45);
        String ua = cut(client == null ? null : client.getUa(), MAX_UA_LENGTH);
        String referer = cut(client == null ? null : client.getReferer(), MAX_REFERER_LENGTH);
        String device = "desktop";
        String browser = null;
        String os = null;
        if (StringUtils.hasText(ua)) {
            if (BOT_UA.matcher(ua).find()) {
                device = "bot";
            } else {
                UserAgent parsed = UserAgentUtil.parse(ua);
                device = parsed.isMobile() ? "mobile" : "desktop";
                browser = parsed.getBrowser() == null ? null : cut(parsed.getBrowser().getName(), 32);
                os = parsed.getOs() == null ? null : cut(parsed.getOs().getName(), 32);
            }
        }
        return new Origin(ip, ua, device, browser, os, referer);
    }

    private record Origin(String ip, String ua, String device, String browser, String os, String referer) {
    }

    private String cut(String text, int max) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private long queryLong(Connection connection, String sql, List<Object> params) throws SQLException {
        Double value = queryDouble(connection, sql, params);
        return value == null ? 0L : Math.round(value);
    }

    private Double queryDouble(Connection connection, String sql, List<Object> params) throws SQLException {
        return queryObject(connection, sql, params, rs -> rs.next() ? rs.getDouble(1) : null);
    }

    private String queryString(Connection connection, String sql, List<Object> params) throws SQLException {
        return queryObject(connection, sql, params, rs -> rs.next() ? rs.getString(1) : null);
    }

    private <T> T queryObject(Connection connection, String sql, List<Object> params, RowReader<T> reader)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, params);
            try (ResultSet set = statement.executeQuery()) {
                return reader.read(set);
            }
        }
    }

    private interface RowReader<T> {
        T read(ResultSet set) throws SQLException;
    }

    private void bind(PreparedStatement statement, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object value = params.get(i);
            if (value instanceof Double number) {
                statement.setDouble(i + 1, number);
            } else if (value instanceof Long longValue) {
                statement.setLong(i + 1, longValue);
            } else {
                statement.setString(i + 1, String.valueOf(value));
            }
        }
    }

    private static final class Where {
        private final StringBuilder sql = new StringBuilder();
        private final List<Object> params = new ArrayList<>();
    }

    private void applyRange(Where where, String start, String end) {
        if (StringUtils.hasText(start)) {
            where.sql.append(" AND created_at>=?");
            where.params.add(lowerBound(start));
        }
        if (StringUtils.hasText(end)) {
            where.sql.append(" AND created_at<=?");
            where.params.add(upperBound(end));
        }
    }

    /**
     * 过滤条件：字段必须命中表单定义或来源列，操作符是封闭集合，值参数绑定。
     * 数字字段按数字比，其余按文本比，这点由定义里的 type 决定而不是由传进来的字符串猜
     */
    private void applyFilters(Where where, SiteDataVO.FormDef form, List<SiteDataVO.Filter> filters) {
        if (filters == null || filters.isEmpty()) {
            return;
        }
        if (filters.size() > MAX_FILTERS) {
            throw new IllegalArgumentException("过滤条件最多 " + MAX_FILTERS + " 个");
        }
        for (SiteDataVO.Filter filter : filters) {
            if (filter == null || !StringUtils.hasText(filter.getField())) {
                throw new IllegalArgumentException("过滤条件缺少字段名");
            }
            String field = filter.getField().trim();
            // 来源列一律按文本比（ip/ua/device 这些没有类型定义可参考），表单字段仍按声明类型
            boolean meta = !declared(form, field) && META_COLUMNS.contains(field);
            String expr = meta ? field : jsonExtract(form, field);
            String type = meta ? "text" : declaredType(form, field);
            String op = lower(filter.getOp(), "eq");
            switch (op) {
                case "eq", "ne", "gt", "gte", "lt", "lte" -> {
                    where.sql.append(" AND ").append(expr).append(compare(op)).append('?');
                    where.params.add(coerce(type, filter.getValue()));
                }
                case "contains" -> {
                    where.sql.append(" AND CAST(" + expr + " AS TEXT) LIKE ?");
                    where.params.add("%" + String.valueOf(filter.getValue()).trim() + "%");
                }
                case "in" -> {
                    List<String> values = filter.getValues();
                    if (values == null || values.isEmpty() || values.size() > 50) {
                        throw new IllegalArgumentException("in 过滤需要 1-50 个值");
                    }
                    where.sql.append(" AND ").append(expr).append(" IN (");
                    for (int i = 0; i < values.size(); i++) {
                        where.sql.append(i == 0 ? "?" : ",?");
                        where.params.add(coerce(type, values.get(i)));
                    }
                    where.sql.append(')');
                }
                default -> throw new IllegalArgumentException("过滤操作符不支持: " + op + "，可用 eq/ne/contains/in/gt/gte/lt/lte");
            }
        }
    }

    private String compare(String op) {
        return switch (op) {
            case "eq" -> "=";
            case "ne" -> "<>";
            case "gt" -> ">";
            case "gte" -> ">=";
            case "lt" -> "<";
            default -> "<=";
        };
    }

    private Object coerce(String type, String value) {
        if ("number".equals(type)) {
            return parseDouble(value);
        }
        if ("checkbox".equals(type)) {
            return isFilled(value) ? 1D : 0D;
        }
        return value == null ? "" : String.valueOf(value).trim();
    }

    private double parseDouble(String value) {
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("该字段是数字，过滤值也要是数字: " + value);
        }
    }

    private String declaredType(SiteDataVO.FormDef form, String field) {
        String name = declaredName(form, field);
        return form.getFields().stream()
                .filter(f -> f.getName().equals(name))
                .map(f -> lower(f.getType(), "text"))
                .findFirst().orElse("text");
    }

    private void requireQuota(String key, int limit, String message) {
        if (limit <= 0) {
            return;
        }
        sweep();
        String bucketKey = key + ":" + hourBucket();
        long count = windows.computeIfAbsent(bucketKey, k -> new AtomicLong()).incrementAndGet();
        if (count > limit) {
            log.warn("站点提交被限流: key={}, count={}, limit={}", bucketKey, count, limit);
            throw new IllegalArgumentException(message);
        }
    }

    /**
     * 只清不属于本小时和上一小时的桶，保留上一小时是为了让跨点的计数不会突然重置
     */
    private void sweep() {
        long now = System.currentTimeMillis();
        long previous = lastSweep.get();
        if (now - previous < 60_000L || !lastSweep.compareAndSet(previous, now)) {
            return;
        }
        String current = hourBucket();
        String last = LocalDateTime.now().minusHours(1).format(HOUR);
        windows.keySet().removeIf(key -> {
            int index = key.lastIndexOf(':');
            String bucket = index < 0 ? "" : key.substring(index + 1);
            return !bucket.equals(current) && !bucket.equals(last);
        });
    }

    private String hourBucket() {
        return LocalDateTime.now().format(HOUR);
    }

    private boolean isFilled(Object value) {
        return value != null && !String.valueOf(value).isBlank();
    }

    private String lower(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim().toLowerCase(Locale.ROOT) : fallback;
    }

    private Double round(Double value) {
        return value == null ? null : Math.round(value * 100d) / 100d;
    }

    private String now() {
        return LocalDateTime.now().format(TS);
    }

    private String lowerBound(String input) {
        String text = normalizeTime(input).trim().replace('T', ' ');
        if (text.length() == 10) {
            return text + " 00:00:00";
        }
        if (text.length() == 16) {
            return text + ":00";
        }
        return text;
    }

    private String upperBound(String input) {
        String text = normalizeTime(input).trim().replace('T', ' ');
        if (text.length() == 10) {
            return text + " 23:59:59";
        }
        if (text.length() == 16) {
            return text + ":59";
        }
        return text;
    }

    private String normalizeTime(String input) {
        String text = input.trim();
        if (!TIME_INPUT.matcher(text).matches()) {
            throw new IllegalArgumentException("时间格式应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss: " + input);
        }
        return text;
    }

    /**
     * 明文 IP 不落库（个人信息），只留一个和站点绑定的短摘要用于限流与独立访客计数
     */
    private String visitorTag(String ip, String siteKey) {
        if (!StringUtils.hasText(ip)) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((ip + "|" + siteKey).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
                if (hex.length() >= 16) {
                    break;
                }
            }
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private Map<String, Object> parse(String json) {
        if (!StringUtils.hasText(json)) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            log.warn("站点记录载荷解析失败，按空对象返回: {}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private String writeJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalArgumentException("提交内容无法保存: " + e.getMessage());
        }
    }
}
