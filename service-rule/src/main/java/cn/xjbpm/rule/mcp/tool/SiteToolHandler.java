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
import cn.xjbpm.rule.service.ImageOptions;
import cn.xjbpm.rule.service.SiteFileService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.SiteVO;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站点 Tool 处理器
 * <p>
 * 供智能助手在对话中创建站点并写入静态网页文件。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class SiteToolHandler {

    private static final int DEFAULT_READ_MAX_BYTES = 60 * 1024;

    /** 一次列出的站点上限，超出时靠 keyword 收窄 */
    private static final int LIST_MAX_SITES = 50;

    private final SiteService siteService;
    private final SiteFileService siteFileService;

    /**
     * 创建站点（建记录 + 建目录）
     */
    public McpSchema.CallToolResult createSite(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String name = McpResponseConverter.getStringParam(args, "name");
            if (name == null || name.isBlank()) {
                return McpResponseConverter.error("参数 name 不能为空");
            }
            SiteVO.Save request = new SiteVO.Save();
            request.setName(name.trim());
            request.setSiteKey(McpResponseConverter.getStringParam(args, "siteKey"));
            request.setDescription(McpResponseConverter.getStringParam(args, "description"));
            request.setAccessMode(McpResponseConverter.getStringParam(args, "accessMode"));
            request.setEnabled(Boolean.TRUE);

            SiteEntity site = siteService.create(request, SiteEntity.SOURCE_AI);
            log.info("智能助手创建站点: siteKey={}, name={}, accessMode={}", site.getSiteKey(), site.getName(), site.getAccessMode());
            Map<String, Object> result = siteResult(site);
            result.put("artifact", "site");
            result.put("message", withAccessHint(site, "站点创建成功，接下来用 write_site_file 写入 index.html 等文件"));
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 写入站点内文件。文本类型直接写；二进制类型（encoding=base64）解码后写入，支持图片处理。
     */
    public McpSchema.CallToolResult writeSiteFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            String path = McpResponseConverter.getStringParam(args, "path");
            String content = McpResponseConverter.getStringParam(args, "content");
            if (path == null || path.isBlank()) {
                return McpResponseConverter.error("参数 path 不能为空");
            }
            if (content == null || content.isBlank()) {
                return McpResponseConverter.error("参数 content 不能为空");
            }

            String encoding = McpResponseConverter.getStringParam(args, "encoding");
            boolean isBinary = "base64".equalsIgnoreCase(encoding);

            SiteVO.FileItem item;
            if (isBinary) {
                byte[] bytes;
                try {
                    String b64 = content;
                    int commaIdx = b64.indexOf(',');
                    if (commaIdx >= 0 && b64.substring(0, Math.min(commaIdx, 100)).startsWith("data:")) {
                        b64 = b64.substring(commaIdx + 1);
                    }
                    bytes = Base64.getDecoder().decode(b64.replaceAll("\\s", ""));
                } catch (IllegalArgumentException e) {
                    return McpResponseConverter.error("content 不是合法的 base64 编码: " + e.getMessage());
                }
                ImageOptions imageOptions = parseImageOptions(args);
                item = siteFileService.writeBinary(site, path.trim(), bytes, imageOptions);
            } else {
                item = siteFileService.write(site, path.trim(), content);
            }

            Map<String, Object> result = siteResult(site);
            result.put("path", item.getPath());
            result.put("size", item.getSize());
            result.put("fileUrl", siteService.buildFileUrl(site, item.getPath()));
            result.put("message", isBinary ? "二进制文件写入成功" : "写入成功");
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    @SuppressWarnings("unchecked")
    private ImageOptions parseImageOptions(Map<String, Object> args) {
        Object optsObj = args.get("imageOptions");
        if (!(optsObj instanceof Map)) {
            return null;
        }
        Map<String, Object> raw = (Map<String, Object>) optsObj;
        ImageOptions opts = new ImageOptions();
        opts.setMaxWidth(McpResponseConverter.getIntParam(raw, "maxWidth", 0));
        opts.setMaxHeight(McpResponseConverter.getIntParam(raw, "maxHeight", 0));
        opts.setResizeMode(McpResponseConverter.getStringParam(raw, "resizeMode"));
        opts.setQuality(McpResponseConverter.getIntParam(raw, "quality", 0));
        opts.setOutputFormat(McpResponseConverter.getStringParam(raw, "outputFormat"));
        return opts.isNoOp() ? null : opts;
    }

    /**
     * 读取站点内文件，修改前先读取原文
     */
    public McpSchema.CallToolResult readSiteFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            String path = McpResponseConverter.getStringParam(args, "path");
            if (path == null || path.isBlank()) {
                return McpResponseConverter.error("参数 path 不能为空");
            }
            Integer maxBytes = McpResponseConverter.getIntParam(args, "maxBytes", DEFAULT_READ_MAX_BYTES);
            SiteVO.FileContent content = siteFileService.read(site, path.trim(), maxBytes);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", content.getPath());
            result.put("size", content.getSize());
            result.put("truncated", content.getTruncated());
            result.put("content", content.getContent());
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 列出站点内文件，用于自检产物完整性
     */
    public McpSchema.CallToolResult listSiteFiles(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            List<SiteVO.FileItem> files = siteFileService.list(site);
            long totalSize = files.stream().mapToLong(SiteVO.FileItem::getSize).sum();

            Map<String, Object> result = siteResult(site);
            result.put("entryExists", siteFileService.entryPageExists(site));
            result.put("fileCount", files.size());
            result.put("totalSize", totalSize);
            result.put("files", files.stream().map(f -> Map.of(
                    "path", f.getPath(),
                    "size", f.getSize()
            )).toList());
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    public McpSchema.CallToolResult deleteSiteFile(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            String path = McpResponseConverter.getStringParam(args, "path");
            if (path == null || path.isBlank()) {
                return McpResponseConverter.error("参数 path 不能为空");
            }
            siteFileService.delete(site, path.trim());
            Map<String, Object> result = siteResult(site);
            result.put("path", path.trim());
            result.put("message", "删除成功");
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 修改站点名称/描述/入口文件/访问模式/启停
     */
    public McpSchema.CallToolResult updateSite(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            SiteEntity site = requireSite(McpResponseConverter.getStringParam(args, "siteKey"));
            SiteVO.Save request = new SiteVO.Save();
            request.setId(site.getId());
            request.setName(McpResponseConverter.getStringParam(args, "name"));
            request.setDescription(McpResponseConverter.getStringParam(args, "description"));
            request.setAccessMode(McpResponseConverter.getStringParam(args, "accessMode"));
            Object enabled = args.get("enabled");
            if (enabled != null) {
                request.setEnabled(Boolean.parseBoolean(enabled.toString()));
            }
            SiteEntity updated = siteService.update(request);
            Map<String, Object> result = siteResult(updated);
            result.put("message", withAccessHint(updated, "站点已更新"));
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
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

    /**
     * 列出当前用户已有的站点。站点操作全靠 siteKey，缺这个工具时 AI 只能猜 key，猜不中就重复建站。
     * 不返回 accessCode：一次列出所有站点的码等于把凭据批量送进模型上下文，
     * 单站的码由 create_site/update_site 给，全部码在【站点】管理页看。
     */
    public McpSchema.CallToolResult listSites(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String keyword = McpResponseConverter.getStringParam(args, "keyword");
            log.debug("listSites keyword={}", keyword);
            SiteVO.ListItem query = new SiteVO.ListItem();
            if (keyword != null && !keyword.isBlank()) {
                query.setName(keyword.trim());
            }
            Page<SiteEntity> page = siteService.findPageOwned(UserContext.getUsername(), query,
                    PageRequest.of(0, LIST_MAX_SITES, Sort.by(Sort.Direction.DESC, "id")));

            List<Map<String, Object>> sites = page.getContent().stream().map(this::siteBrief).toList();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("count", sites.size());
            result.put("total", page.getTotalElements());
            result.put("sites", sites);
            if (sites.size() < page.getTotalElements()) {
                result.put("message", "共 " + page.getTotalElements() + " 个站点，只列出前 " + sites.size() + " 个，用 keyword 按名称缩小范围");
            }
            log.info("listSites 执行完成, 返回站点数={}", sites.size());
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            log.warn("listSites 参数错误: {}", e.getMessage());
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("listSites 执行异常", e);
            return McpResponseConverter.error(e);
        }
    }

    private Map<String, Object> siteBrief(SiteEntity site) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("siteKey", site.getSiteKey());
        item.put("name", site.getName());
        item.put("description", site.getDescription());
        item.put("entryPage", site.getEntryPage());
        item.put("enabled", site.getEnabled());
        item.put("accessMode", site.getAccessMode());
        item.put("fileCount", site.getFileCount());
        item.put("totalSize", site.getTotalSize());
        item.put("siteUrl", siteService.buildAccessUrl(site));
        return item;
    }

    private Map<String, Object> siteResult(SiteEntity site) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("siteKey", site.getSiteKey());
        result.put("name", site.getName());
        result.put("entryPage", site.getEntryPage());
        result.put("accessMode", site.getAccessMode());
        String accessCode = siteService.plainAccessCode(site);
        result.put("accessCode", accessCode != null ? accessCode : "");
        result.put("enabled", site.getEnabled());
        result.put("fileCount", site.getFileCount());
        result.put("totalSize", site.getTotalSize());
        result.put("siteUrl", siteService.buildAccessUrl(site));
        return result;
    }

    /** 访问码模式必须把码交给用户，否则站点打不开 */
    private String withAccessHint(SiteEntity site, String message) {
        return SiteEntity.ACCESS_MODE_CODE.equals(site.getAccessMode())
                ? message + "；该站点受访问码保护，请把 accessCode 一并告知用户"
                : message;
    }
}
