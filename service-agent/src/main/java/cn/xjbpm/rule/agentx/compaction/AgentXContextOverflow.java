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
package cn.xjbpm.rule.agentx.compaction;

import io.agentscope.core.model.ModelHttpException;
import io.agentscope.extensions.model.openai.exception.OpenAIException;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型侧上下文超限识别与窗口解析。
 * <p>
 * OpenAI 兼容提供方对超限普遍返回 400（个别 413/422），措辞各不相同；这里按
 * 「状态码 + 关键词」双重判定，避免把普通参数错误当成超限。报错文本里通常带有
 * 服务端声明的真实窗口，按常见格式解析；解析不到返回 0，由调用方按估算收敛。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXContextOverflow {

    private static final int CAUSE_GUARD = 20;
    private static final int MIN_WINDOW = 1_024;
    private static final int MAX_WINDOW = 4_000_000;

    private static final List<String> PHRASES = List.of(
            "context length",
            "context_length_exceeded",
            "context window",
            "maximum context",
            "token limit",
            "too many tokens",
            "prompt is too long",
            "input is too long",
            "input length exceeds",
            "range of input length",
            "reduce the length",
            "maximum number of tokens",
            "上下文长度",
            "最大上下文",
            "输入长度超过");

    /** 窗口值固定在分组 1；按特异性从高到低尝试。 */
    private static final List<Pattern> WINDOW_PATTERNS = List.of(
            Pattern.compile("\\d+\\s*tokens?\\s*>\\s*(\\d+)", Pattern.CASE_INSENSITIVE),
            Pattern.compile("max(?:imum)? context length[^0-9]{0,10}(\\d{4,9})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("max(?:imum)? (?:input|prompt) (?:length|tokens?)[^0-9]{0,10}(\\d{4,9})",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\[\\s*1\\s*,\\s*(\\d{4,9})\\s*\\]"),
            Pattern.compile("(?:context|prompt)[\\s_-]*(?:length|window)[^0-9]{0,15}(\\d{4,9})",
                    Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?:token limit|max_tokens|maximum (?:allowed )?tokens"
                    + "|maximum number of tokens)[^0-9]{0,20}(\\d{4,9})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("maximum (?:is|of|allowed)[^0-9]{0,10}(\\d{4,9})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("(?:上限|最多)[^0-9]{0,10}(\\d{4,9})"));

    private AgentXContextOverflow() {
    }

    /** 是否为上下文超限：HTTP 400/413/422（或无状态码）且报错文本命中超限关键词。 */
    public static boolean isOverflow(Throwable error) {
        if (error == null) {
            return false;
        }
        Integer status = status(error);
        if (status != null && status != 400 && status != 413 && status != 422) {
            return false;
        }
        String text = text(error).toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return false;
        }
        for (String phrase : PHRASES) {
            if (text.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    /** 解析服务端报出的真实窗口；解析不到或数值不合理返回 0。 */
    public static int reportedWindow(Throwable error) {
        if (error == null) {
            return 0;
        }
        String text = text(error);
        if (text.isEmpty()) {
            return 0;
        }
        for (Pattern pattern : WINDOW_PATTERNS) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                int window = parseWindow(matcher.group(1));
                if (window > 0) {
                    return window;
                }
            }
        }
        return 0;
    }

    private static int parseWindow(String value) {
        try {
            long parsed = Long.parseLong(value.trim());
            if (parsed >= MIN_WINDOW && parsed <= MAX_WINDOW) {
                return (int) parsed;
            }
        } catch (NumberFormatException ignored) {
            // 非数字分组直接跳过
        }
        return 0;
    }

    private static Integer status(Throwable error) {
        Throwable cursor = error;
        for (int i = 0; cursor != null && i < CAUSE_GUARD; i++) {
            if (cursor instanceof ModelHttpException http && http.getStatusCode() != null) {
                return http.getStatusCode();
            }
            if (cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    /** 汇总异常链消息与 OpenAI 错误的 code/响应体，供关键词与窗口解析使用。 */
    private static String text(Throwable error) {
        StringBuilder text = new StringBuilder();
        Throwable cursor = error;
        for (int i = 0; cursor != null && i < CAUSE_GUARD; i++) {
            append(text, cursor.getMessage());
            if (cursor instanceof OpenAIException openAi) {
                append(text, openAi.getErrorCode());
                append(text, openAi.getResponseBody());
            }
            if (cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        return text.toString();
    }

    private static void append(StringBuilder text, String part) {
        if (part != null && !part.isBlank()) {
            text.append('\n').append(part);
        }
    }
}
