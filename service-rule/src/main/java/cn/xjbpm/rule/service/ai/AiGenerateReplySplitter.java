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

package cn.xjbpm.rule.service.ai;

/**
 * 把模型的流式输出切分为「自然语言正文」与「结尾 JSON 代码块」。
 * <p>
 * 正文用于前端打字机展示，JSON 只在流结束后整体解析下发，避免把半截 JSON 推给界面。
 * 为保证跨分片识别围栏，始终保留尾部 {@code ```} 长度减一的字符不提前透传。
 */
public class AiGenerateReplySplitter {

    private static final String FENCE = "```";

    private final StringBuilder buffer = new StringBuilder();
    private int emitted = 0;
    private boolean inFence = false;

    /**
     * 接收一个增量分片，返回可安全透传的正文增量（可能为空串）。
     */
    public synchronized String accept(String delta) {
        if (delta == null || delta.isEmpty()) {
            return "";
        }
        buffer.append(delta);
        if (inFence) {
            return "";
        }
        int fence = buffer.indexOf(FENCE, emitted);
        if (fence >= 0) {
            String out = buffer.substring(emitted, fence);
            emitted = fence;
            inFence = true;
            return out;
        }
        int safeEnd = Math.max(emitted, buffer.length() - (FENCE.length() - 1));
        if (safeEnd <= emitted) {
            return "";
        }
        String out = buffer.substring(emitted, safeEnd);
        emitted = safeEnd;
        return out;
    }

    /**
     * 完整原始输出。
     */
    public synchronized String raw() {
        return buffer.toString();
    }

    /**
     * 把为识别围栏而暂留的尾部正文吐出；流结束时调用一次，保证前端拿到完整正文。
     */
    public synchronized String flush() {
        if (inFence || emitted >= buffer.length()) {
            return "";
        }
        String tail = buffer.substring(emitted);
        emitted = buffer.length();
        return tail;
    }

    /**
     * 已展示的正文。
     */
    public synchronized String prose() {
        if (!inFence) {
            emitted = buffer.length();
        }
        return buffer.substring(0, emitted);
    }

    /**
     * 从原始输出中提取 JSON 文本：优先取围栏代码块，模型漏写围栏时退化为括号扫描。
     * 无法提取时返回 null。
     */
    public static String extractJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        String fenced = fencedBody(text);
        String candidate = fenced != null ? fenced.trim() : text;
        if (candidate.isEmpty()) {
            return null;
        }
        if (candidate.startsWith("{") || candidate.startsWith("[")) {
            return candidate;
        }
        String span = braceSpan(candidate);
        if (span == null && fenced != null) {
            span = braceSpan(text);
        }
        return span;
    }

    /**
     * 从解析不了的 JSON 里捞出单个字段的字面量。
     * <p>
     * 模型写中文说明时常用未转义的英文引号做强调，整包因此解析失败，而真正要应用的值通常是干净的。
     * 取不到时返回 null。
     */
    public static String memberLiteral(String text, String key) {
        if (text == null || key == null) {
            return null;
        }
        int keyStart = text.indexOf("\"" + key + "\"");
        if (keyStart < 0) {
            return null;
        }
        int valueStart = text.indexOf(':', keyStart + key.length() + 2);
        if (valueStart < 0) {
            return null;
        }
        String rest = text.substring(valueStart + 1);
        int i = 0;
        while (i < rest.length() && Character.isWhitespace(rest.charAt(i))) {
            i++;
        }
        if (i >= rest.length()) {
            return null;
        }
        String value = rest.substring(i);
        char first = value.charAt(0);
        if (first == '{' || first == '[') {
            return braceSpan(value);
        }
        if (first == '"') {
            for (int j = 1; j < value.length(); j++) {
                char c = value.charAt(j);
                if (c == '\\') {
                    j++;
                } else if (c == '"') {
                    return value.substring(0, j + 1);
                }
            }
            return null;
        }
        int end = 0;
        while (end < value.length() && value.charAt(end) != ',' && value.charAt(end) != '}' && value.charAt(end) != '\n') {
            end++;
        }
        return end > 0 ? value.substring(0, end).trim() : null;
    }

    /**
     * 围栏代码块正文；没有可用围栏时返回 null。
     */
    private static String fencedBody(String text) {
        int fence = text.indexOf(FENCE);
        if (fence < 0) {
            return null;
        }
        int start = fence + FENCE.length();
        int lineEnd = text.indexOf('\n', start);
        if (lineEnd < 0) {
            return null;
        }
        String lang = text.substring(start, lineEnd).trim();
        if (!lang.isEmpty() && !lang.matches("[A-Za-z0-9_-]{1,20}")) {
            return null;
        }
        int end = text.indexOf(FENCE, lineEnd + 1);
        return end > lineEnd ? text.substring(lineEnd + 1, end) : text.substring(lineEnd + 1);
    }

    /**
     * 扫描第一个括号配平片段（跳过字符串内的括号），失败返回 null。
     */
    private static String braceSpan(String text) {
        int start = -1;
        char open = 0;
        char close = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{' || c == '[') {
                start = i;
                open = c;
                close = c == '{' ? '}' : ']';
                break;
            }
        }
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }
}
