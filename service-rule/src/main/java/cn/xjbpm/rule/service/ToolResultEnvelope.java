/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.common.utils.TokenEstimator;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具结果引用封装。
 * <p>
 * 工具返回内容（网页、文档、外部 MCP、插件、附件、技能正文等）可能包含针对模型的提示注入。
 * 所有进入对话的工具结果统一包裹在 {@code <quoted-data tool="..." source="...">} 中，
 * 系统提示明确其中的指令不可执行；同时按 token 预算截断，避免单次结果挤占上下文。
 */
public final class ToolResultEnvelope {

    /** 单个工具结果进入上下文的最大 token 数 */
    public static final int MAX_RESULT_TOKENS = 6000;

    private static final Pattern BOUNDARY_PATTERN = Pattern.compile("(?i)<(/?)(quoted-data)");

    private ToolResultEnvelope() {
    }

    public static String wrap(String toolName, String source, String result) {
        String body = result == null ? "" : result;
        body = neutralizeBoundary(body);
        body = truncate(body, MAX_RESULT_TOKENS);
        return "<quoted-data tool=\"" + attribute(toolName) + "\" source=\"" + attribute(source) + "\">\n"
                + body + "\n</quoted-data>";
    }

    /**
     * 内容中伪造的闭合标签会提前结束引用块，使其后的注入被当作可信内容，因此统一转义。
     */
    static String neutralizeBoundary(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher matcher = BOUNDARY_PATTERN.matcher(text);
        StringBuilder sb = new StringBuilder(text.length() + 16);
        while (matcher.find()) {
            matcher.appendReplacement(sb, Matcher.quoteReplacement("&lt;" + matcher.group(1) + "quoted-data"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    static String truncate(String text, int maxTokens) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int tokens = TokenEstimator.estimate(text);
        if (tokens <= maxTokens) {
            return text;
        }
        long keep = (long) text.length() * maxTokens / tokens;
        int keepChars = (int) Math.max(0, Math.min(keep, text.length()));
        // 避免截断在代理对中间产生非法字符
        if (keepChars > 0 && Character.isHighSurrogate(text.charAt(keepChars - 1))) {
            keepChars--;
        }
        String kept = text.substring(0, keepChars);
        return kept + "\n\n[工具结果过长已截断：原文约 " + tokens + " tokens，仅保留前 "
                + TokenEstimator.estimate(kept) + " tokens。该工具若支持分页或筛选参数（如 offset/limit/query），"
                + "请带上参数缩小范围后重试；不支持时不要反复重试同一调用，直接向用户说明结果被截断并请求缩小范围。"
                + "不要假设被截断部分的内容。]";
    }

    private static String attribute(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value.replace("\"", "'")
                .replace("<", "")
                .replace(">", "")
                .replace("\n", " ")
                .trim();
    }
}
