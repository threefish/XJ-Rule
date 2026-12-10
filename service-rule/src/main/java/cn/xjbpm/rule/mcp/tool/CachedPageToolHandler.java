/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at:
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.WebPageCacheService;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 缓存网页读取工具（read_cached_page）
 * <p>
 * 配合 fetch_url 使用：fetch_url 返回 cacheId 与大纲（outline），
 * 本工具按 cacheId 分页读取缓存全文，避免一次性将整页内容放入上下文。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class CachedPageToolHandler {

    private static final int DEFAULT_MAX_LENGTH = 8000;

    private final WebPageCacheService cacheService;

    public McpSchema.CallToolResult readCachedPage(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            String cacheId = McpResponseConverter.getStringParam(args, "cacheId");
            if (cacheId == null || cacheId.isBlank()) {
                return McpResponseConverter.error("缺少必填参数 cacheId");
            }
            int offset = Math.max(0, McpResponseConverter.getIntParam(args, "offset", 0));
            int maxLength = McpResponseConverter.getIntParam(args, "maxLength", DEFAULT_MAX_LENGTH);
            String heading = McpResponseConverter.getStringParam(args, "heading");

            WebPageCacheService.CacheEntry entry = cacheService.find(cacheId.strip(), UserContext.stamp());
            if (entry == null) {
                return McpResponseConverter.error("缓存不存在或已被清理: cacheId=" + cacheId
                        + "，请使用 fetch_url 重新抓取（可传 forceRefresh=true）");
            }

            String content = cacheService.readContent(entry);
            if (content == null) {
                return McpResponseConverter.error("读取缓存文件失败: " + entry.path());
            }

            log.info("read_cached_page: cacheId={}, url={}, offset={}, heading={}",
                    cacheId, LogMaskUtils.maskUrl(entry.url()), offset, heading);

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("cacheId", entry.cacheId());
            response.put("url", entry.url());
            response.put("title", entry.title());
            response.put("fetchedAt", entry.fetchedAt().toString());
            response.put("totalLength", content.length());

            if (heading != null && !heading.isBlank()) {
                // 按大纲标题读取指定章节
                String section = extractSection(content, heading.strip());
                if (section == null) {
                    response.put("content", "");
                    response.put("error", "未找到标题: " + heading
                            + "，请先通过 fetch_url 返回的 outline 确认可用标题");
                    response.put("outline", WebPageCacheService.extractOutline(content, 50));
                    return McpResponseConverter.success(response);
                }
                boolean truncated = section.length() > maxLength;
                response.put("heading", heading.strip());
                response.put("sectionLength", section.length());
                response.put("content", McpResponseConverter.truncate(section, maxLength));
                response.put("truncated", truncated);
                return McpResponseConverter.success(response);
            }

            // 按 offset/maxLength 分页读取
            if (offset >= content.length()) {
                response.put("offset", offset);
                response.put("content", "");
                response.put("eof", true);
                return McpResponseConverter.success(response);
            }
            int end = Math.min(content.length(), offset + maxLength);
            response.put("offset", offset);
            response.put("length", end - offset);
            response.put("eof", end >= content.length());
            response.put("content", content.substring(offset, end));
            return McpResponseConverter.success(response);

        } catch (Exception e) {
            log.error("read_cached_page 异常: cacheId={}", args.get("cacheId"), e);
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 提取指定标题对应的章节：从匹配的标题行开始，到下一个同级或更高级标题前结束。
     * 标题匹配规则：忽略 # 前缀与首尾空白后，精确相等或包含关系均视为命中。
     */
    public static String extractSection(String markdown, String heading) {
        String[] lines = markdown.split("\n");
        int startIdx = -1;
        int startLevel = 0;
        String target = normalizeHeading(heading);

        boolean inCodeBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String stripped = lines[i].stripLeading();
            if (stripped.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                continue;
            }
            if (inCodeBlock || !stripped.startsWith("#")) continue;
            int level = 0;
            while (level < stripped.length() && stripped.charAt(level) == '#') level++;
            if (level > 6 || (level < stripped.length() && stripped.charAt(level) != ' ')) continue;
            String text = normalizeHeading(stripped.substring(level));
            if (text.equals(target) || text.contains(target) || target.contains(text)) {
                startIdx = i;
                startLevel = level;
                break;
            }
        }
        if (startIdx < 0) return null;

        List<String> section = new ArrayList<>();
        section.add(lines[startIdx]);
        inCodeBlock = false;
        for (int i = startIdx + 1; i < lines.length; i++) {
            String stripped = lines[i].stripLeading();
            if (stripped.startsWith("```")) {
                inCodeBlock = !inCodeBlock;
                section.add(lines[i]);
                continue;
            }
            if (!inCodeBlock && stripped.startsWith("#")) {
                int level = 0;
                while (level < stripped.length() && stripped.charAt(level) == '#') level++;
                if (level <= 6 && (level >= stripped.length() || stripped.charAt(level) == ' ') && level <= startLevel) {
                    break;
                }
            }
            section.add(lines[i]);
        }
        return String.join("\n", section).strip();
    }

    private static String normalizeHeading(String text) {
        return text == null ? "" : text.replace("#", "").strip().toLowerCase();
    }
}
