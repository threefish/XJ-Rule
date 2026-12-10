/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.mcp.tool.CachedPageToolHandler;
import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 网页缓存核心逻辑单元测试（不依赖 Spring 上下文）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WebPageCacheLogicTest {

    @Test
    void saveAndReadRoundTrip(@TempDir Path tempDir) {
        RuleProperties ruleProperties = new RuleProperties();
        ruleProperties.setAttachmentPath(tempDir.toString());
        WebPageCacheService service = new WebPageCacheService(ruleProperties, new RuleServiceProperties());
        service.init();

        String url = "https://example.com/docs/guide#section-1";
        String owner = "alice";
        String markdown = "# 标题一\n\n正文内容。\n\n## 小节\n\n- 项目A\n- 项目B\n";
        WebPageCacheService.CacheEntry entry = service.save(url, owner, Map.of(),
                "示例页面", 200, "text/html", markdown);
        assertNotNull(entry);
        assertEquals(markdown.length(), entry.contentLength());
        assertEquals(owner, entry.owner());

        // 同一 URL（含 fragment 归一化）命中缓存
        assertEquals(entry.cacheId(), service.cacheIdFor("https://example.com/docs/guide", owner, Map.of()));
        WebPageCacheService.CacheEntry fresh = service.findFresh(service.cacheIdFor(url, owner, Map.of()));
        assertNotNull(fresh);
        assertEquals("示例页面", fresh.title());
        assertEquals(markdown, service.readContent(fresh));

        // 缓存按归属隔离：其他用户即使拿到 cacheId 也读不到
        assertNotNull(service.find(entry.cacheId(), owner));
        assertNull(service.find(entry.cacheId(), "bob"));
        assertNotEquals(entry.cacheId(), service.cacheIdFor(url, "bob", Map.of()));
    }

    @Test
    void outlineExtraction() {
        String md = "# H1\n\n文本\n\n## H2\n\n```\n# 代码块里的注释不算标题\n```\n\n### H3\n\n#### H4不算\n";
        List<String> outline = WebPageCacheService.extractOutline(md, 50);
        assertEquals(List.of("# H1", "## H2", "### H3"), outline);
    }

    @Test
    void sectionExtraction() {
        String md = "# 总览\n\n介绍文字。\n\n## 安装\n\n安装步骤。\n\n### 前置条件\n\n依赖说明。\n\n## 使用\n\n使用方法。\n";
        // 读取 "## 安装" 章节：包含子标题，遇到同级 "## 使用" 停止
        String section = CachedPageToolHandler.extractSection(md, "安装");
        assertNotNull(section);
        assertTrue(section.startsWith("## 安装"));
        assertTrue(section.contains("### 前置条件"));
        assertFalse(section.contains("使用方法"));
        // 大小写/精确匹配
        assertNotNull(CachedPageToolHandler.extractSection(md, "使用"));
        // 不存在的标题
        assertNull(CachedPageToolHandler.extractSection(md, "不存在的章节"));
    }

    @Test
    void frontmatterParsing() {
        String raw = "---\nurl: https://a.com/x\ntitle: \"含: 冒号的标题\"\nfetchedAt: 2026-10-17T01:00:00Z\nstatusCode: 200\ncontentType: text/html\ncontentLength: 42\n---\n\n# 正文\n";
        var meta = WebPageCacheService.parseFrontmatter(raw);
        assertEquals("https://a.com/x", meta.get("url"));
        assertEquals("含: 冒号的标题", meta.get("title"));
        assertEquals("200", meta.get("statusCode"));
        assertEquals("# 正文\n", WebPageCacheService.stripFrontmatter(raw));
    }
}
