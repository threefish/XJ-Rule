/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.FileAccessUrlHelper;
import cn.xjbpm.rule.service.SiteDataService;
import cn.xjbpm.rule.service.SiteFormService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.SiteDataVO;
import cn.xjbpm.rule.vo.common.PageVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站点数据 Tool 处理器
 * <p>
 * 供智能助手在对话里定义表单、按条件取记录和做统计。统计只暴露 groupBy/metric 这类封闭选项，
 * 不给模型任何 SQL 入口——一次幻觉换不回采集到的数据。
 * 同样地，这里没有删除记录的工具，清理只留在管理端。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class SiteDataToolHandler {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private final SiteService siteService;
    private final SiteFormService siteFormService;
    private final SiteDataService siteDataService;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final ObjectMapper objectMapper;

    /**
     * 新增或覆盖一个表单定义（写进站点的 forms.json）
     */
    public McpSchema.CallToolResult saveSiteForm(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            SiteDataVO.FormDef form = convert(args.get("form"), SiteDataVO.FormDef.class);
            if (form == null || form.getKey() == null || form.getKey().isBlank()) {
                return McpResponseConverter.error("参数 form 必须带 key，如 {\"key\":\"contact\",\"fields\":[...]}");
            }
            SiteDataVO.FormDef saved = siteFormService.requireValidForm(form);
            siteFormService.saveForm(site, saved, null);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("siteKey", site.getSiteKey());
            result.put("formKey", saved.getKey());
            result.put("label", saved.getLabel());
            result.put("fields", saved.getFields());
            result.put("formsFile", SiteFormService.FORMS_FILE);
            result.put("submitPath", submitPath(site, saved.getKey()));
            result.put("submitUrl", submitUrl(site, saved.getKey()));
            result.put("message", "表单定义已保存。页面里 fetch(submitPath, {method:'POST', "
                    + "headers:{'content-type':'text/plain'}, body:JSON.stringify(data)}) 即可收集");
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("站点表单定义异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 列出站点已有表单：定义 + 已收行数 + 提交地址
     */
    public McpSchema.CallToolResult listSiteForms(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            SiteDataVO.Overview overview = siteDataService.overview(site);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("siteKey", site.getSiteKey());
            result.put("dataEnabled", overview.getDataEnabled());
            result.put("dbExists", overview.getDbExists());
            result.put("dbSizeBytes", overview.getDbSizeBytes());
            result.put("totalRows", overview.getTotalRows());
            result.put("maxRowsPerForm", overview.getMaxRowsPerForm());
            List<Map<String, Object>> forms = new ArrayList<>();
            for (SiteDataVO.FormStat stat : overview.getForms()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("formKey", stat.getForm().getKey());
                item.put("label", stat.getForm().getLabel());
                item.put("rowCount", stat.getRowCount());
                item.put("lastCreatedAt", stat.getLastCreatedAt());
                item.put("submitPath", stat.getSubmitPath());
                item.put("fields", stat.getForm().getFields().stream().map(f -> Map.of(
                        "name", f.getName(),
                        "type", f.getType(),
                        "label", f.getLabel() == null ? f.getName() : f.getLabel()
                )).toList());
                forms.add(item);
            }
            result.put("forms", forms);
            result.put("message", overview.getMessage() != null ? overview.getMessage()
                    : "统计优先用 aggregate_site_records，不要为了算总数把记录整页拉回上下文");
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("站点表单列表异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 移除一个表单定义。历史数据留在库里，误删定义不该连带丢采集结果
     */
    public McpSchema.CallToolResult removeSiteForm(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            String formKey = McpResponseConverter.getStringParam(args, "formKey");
            if (formKey == null || formKey.isBlank()) {
                return McpResponseConverter.error("参数 formKey 不能为空");
            }
            siteFormService.removeForm(site, formKey.trim(), null);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("siteKey", site.getSiteKey());
            result.put("formKey", formKey.trim());
            result.put("message", "定义已移除，页面提交会提示表单不存在；已采集的数据仍然保留，"
                    + "用同样的 key 重新 save_site_form 就能继续看到");
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("站点表单定义移除异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 按条件取记录明细，最新在前
     */
    public McpSchema.CallToolResult querySiteRecords(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            SiteDataVO.RecordQuery query = new SiteDataVO.RecordQuery();
            query.setId(site.getId());
            query.setFormKey(requireFormKey(args));
            query.setStart(McpResponseConverter.getStringParam(args, "start"));
            query.setEnd(McpResponseConverter.getStringParam(args, "end"));
            query.setFilters(filters(args));

            int page = Math.max(McpResponseConverter.getIntParam(args, "page", 0), 0);
            int size = Math.min(Math.max(McpResponseConverter.getIntParam(args, "size", DEFAULT_PAGE_SIZE), 1),
                    MAX_PAGE_SIZE);
            PageVO<SiteDataVO.RecordItem> pageResult = siteDataService.records(site, query,
                    PageRequest.of(page, size));
            SiteDataVO.FormDef form = siteFormService.findForm(site, query.getFormKey());

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("formKey", query.getFormKey());
            data.put("label", form == null ? query.getFormKey() : form.getLabel());
            data.put("total", pageResult.getTotalElements());
            data.put("page", pageResult.getNumber());
            data.put("size", pageResult.getSize());
            data.put("records", pageResult.getContent());
            if (pageResult.getTotalElements() > (long) (page + 1) * size) {
                data.put("message", "还有更多记录，问数时用 aggregate_site_records 统计而不是翻页拉全");
            }
            return McpResponseConverter.success(data);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("站点记录查询异常", e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 统计：分组维度是时间桶或定义内字段，指标是固定枚举
     */
    public McpSchema.CallToolResult aggregateSiteRecords(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            SiteDataVO.AggregateRequest request = new SiteDataVO.AggregateRequest();
            request.setId(site.getId());
            request.setFormKey(requireFormKey(args));
            request.setGroupBy(McpResponseConverter.getStringParam(args, "groupBy"));
            request.setMetric(McpResponseConverter.getStringParam(args, "metric"));
            request.setMetricField(McpResponseConverter.getStringParam(args, "metricField"));
            request.setStart(McpResponseConverter.getStringParam(args, "start"));
            request.setEnd(McpResponseConverter.getStringParam(args, "end"));
            request.setFilters(filters(args));
            // 不传就留给服务默认值：这里填 0 会被当成"只要一个桶"
            Long limit = McpResponseConverter.getLongParam(args, "limit");
            if (limit != null) {
                request.setLimit(limit.intValue());
            }

            SiteDataVO.AggregateResult result = siteDataService.aggregate(site, request);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("formKey", result.getFormKey());
            data.put("groupBy", result.getGroupBy());
            data.put("metric", result.getMetric());
            data.put("metricField", result.getMetricField());
            data.put("total", result.getTotal());
            data.put("groups", result.getGroups());
            data.put("buckets", result.getBuckets());
            data.put("truncated", result.getTruncated());
            if (Boolean.TRUE.equals(result.getTruncated())) {
                data.put("message", "分组数超过 limit 已截断，缩小时间范围或调大 limit");
            }
            return McpResponseConverter.success(data);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("站点数据统计异常", e);
            return McpResponseConverter.error(e);
        }
    }

    private String requireFormKey(Map<String, Object> args) {
        String formKey = McpResponseConverter.getStringParam(args, "formKey");
        if (formKey == null || formKey.isBlank()) {
            throw new IllegalArgumentException("参数 formKey 不能为空，先用 list_site_forms 查有哪些表单");
        }
        return formKey.trim();
    }

    private List<SiteDataVO.Filter> filters(Map<String, Object> args) {
        Object raw = args.get("filters");
        if (raw == null) {
            return null;
        }
        return objectMapper.convertValue(raw, new TypeReference<List<SiteDataVO.Filter>>() {
        });
    }

    private <T> T convert(Object raw, Class<T> type) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String text) {
            try {
                return objectMapper.readValue(text, type);
            } catch (Exception e) {
                throw new IllegalArgumentException(type.getSimpleName() + " 不是合法 JSON 对象: " + e.getMessage());
            }
        }
        return objectMapper.convertValue(raw, type);
    }

    private String submitPath(SiteEntity site, String formKey) {
        return "/d/" + site.getSiteKey() + "/" + formKey;
    }

    private String submitUrl(SiteEntity site, String formKey) {
        return fileAccessUrlHelper.buildSiteDataUrl(site.getSiteKey(), formKey);
    }

    /**
     * 对话内只能操作当前用户名下的站点，管理员也不例外；越权按“不存在”处理
     */
    private SiteEntity requireSite(String siteKey) {
        if (siteKey == null || siteKey.isBlank()) {
            throw new IllegalArgumentException("参数 siteKey 不能为空");
        }
        SiteEntity site = siteService.findByKey(siteKey.trim())
                .orElseThrow(() -> new IllegalArgumentException(
                        "站点不存在: " + siteKey + "，用 list_sites 核对站点标识"));
        String owner = UserContext.getUsername();
        if (owner == null || !owner.equals(site.getOwnerId())) {
            throw new IllegalArgumentException(
                    "站点不存在: " + siteKey + "，用 list_sites 核对站点标识");
        }
        return site;
    }
}
