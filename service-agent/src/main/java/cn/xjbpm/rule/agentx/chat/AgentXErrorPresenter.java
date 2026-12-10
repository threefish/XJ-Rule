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
package cn.xjbpm.rule.agentx.chat;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.compaction.AgentXContextOverflow;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.extensions.model.openai.exception.OpenAIException;

import javax.net.ssl.SSLException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * 运行异常的用户化呈现：稳定错误码 + 中文标题/说明 + 原始技术详情。
 * <p>
 * 模型提供方（OpenAI 兼容接口）的 HTTP 错误经 {@link ModelHttpException} 暴露状态码与响应体，
 * 这里据此给出可操作的中文提示，并把服务端返回的 detail/message 原样并入说明；
 * 原始根因保存在 {@code detail}，供前端「技术详情」展开查看。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXErrorPresenter {

    public static final String CODE_AUTH = "MODEL_AUTH_FAILED";
    public static final String CODE_FORBIDDEN = "MODEL_FORBIDDEN";
    public static final String CODE_NOT_FOUND = "MODEL_NOT_FOUND";
    public static final String CODE_RATE_LIMITED = "MODEL_RATE_LIMITED";
    public static final String CODE_BAD_REQUEST = "MODEL_BAD_REQUEST";
    public static final String CODE_CONTEXT_OVERFLOW = "MODEL_CONTEXT_OVERFLOW";
    public static final String CODE_UNAVAILABLE = "MODEL_UNAVAILABLE";
    public static final String CODE_TIMEOUT = "MODEL_TIMEOUT";
    public static final String CODE_UNREACHABLE = "MODEL_UNREACHABLE";
    public static final String CODE_FAILED = "RUN_FAILED";

    private static final int MESSAGE_MAX = 200;
    private static final int DETAIL_MAX = 500;
    private static final int HINT_MAX = 120;
    private static final int CAUSE_GUARD = 20;

    private AgentXErrorPresenter() {
    }

    public record Presented(String code, String title, String message, String detail) {
    }

    /** 兜底呈现：异常缺失或无法分类时使用。 */
    public static Presented fallback() {
        return new Presented(CODE_FAILED, "回复生成失败", "运行失败，请稍后重试。", null);
    }

    public static Presented present(Throwable error, ObjectMapper mapper) {
        if (error == null) {
            return fallback();
        }
        String detail = truncate(singleLine(rootMessage(error)), DETAIL_MAX);
        if (AgentXContextOverflow.isOverflow(error)) {
            return new Presented(CODE_CONTEXT_OVERFLOW, "上下文超出模型窗口",
                    "本次对话已超出模型的上下文窗口；请新建会话，或手动压缩上下文后重试。", detail);
        }
        AgentXException agentX = find(error, AgentXException.class);
        if (agentX != null && LlmQuotaService.QUOTA_EXCEEDED_CODE.equals(agentX.getCode())) {
            return new Presented(LlmQuotaService.QUOTA_EXCEEDED_CODE, "AI 用量已达上限",
                    truncate(agentX.getMessage(), MESSAGE_MAX), detail);
        }
        if (agentX != null && LlmQuotaService.CONCURRENCY_EXCEEDED_CODE.equals(agentX.getCode())) {
            return new Presented(LlmQuotaService.CONCURRENCY_EXCEEDED_CODE, "对话并发已达上限",
                    truncate(agentX.getMessage(), MESSAGE_MAX), detail);
        }
        ModelHttpException http = find(error, ModelHttpException.class);
        if (http != null && http.getStatusCode() != null) {
            return fromHttp(http, detail, mapper);
        }
        if (find(error, HttpTimeoutException.class) != null
                || find(error, TimeoutException.class) != null
                || containsTimeout(error)) {
            return new Presented(CODE_TIMEOUT, "模型响应超时",
                    "请稍后重试；若持续超时，可更换更快的模型或提供方。", detail);
        }
        if (find(error, SSLException.class) != null) {
            return new Presented(CODE_UNREACHABLE, "模型服务 TLS 连接失败",
                    "请检查网络与「模型管理」中 Base URL 的协议、证书配置。", detail);
        }
        if (find(error, ConnectException.class) != null || find(error, UnknownHostException.class) != null) {
            return new Presented(CODE_UNREACHABLE, "无法连接模型服务",
                    "请检查网络连通性与「模型管理」中的 Base URL 配置。", detail);
        }
        String message = detail == null || detail.isBlank()
                ? "运行失败，请稍后重试。" : truncate(detail, MESSAGE_MAX);
        return new Presented(CODE_FAILED, "回复生成失败", message,
                message.equals(detail) ? null : detail);
    }

    private static Presented fromHttp(ModelHttpException http, String detail, ObjectMapper mapper) {
        int status = http.getStatusCode();
        String body = http instanceof OpenAIException openAi ? openAi.getResponseBody() : null;
        String hint = providerHint(body, mapper);
        String suffix = hint == null ? "" : "（服务端提示：" + hint + "）";
        return switch (status) {
            case 401 -> new Presented(CODE_AUTH, "模型服务鉴权失败",
                    "API Key 无效、缺失或格式不正确，请到「模型管理」检查该提供方的密钥配置。" + suffix, detail);
            case 403 -> new Presented(CODE_FORBIDDEN, "模型服务拒绝访问",
                    "请确认 API Key 是否具备该模型权限，或该模型是否已开通。" + suffix, detail);
            case 404 -> new Presented(CODE_NOT_FOUND, "模型不存在",
                    "请到「模型管理」确认该提供方下的模型名称是否正确。" + suffix, detail);
            case 429 -> new Presented(CODE_RATE_LIMITED, "模型服务限流或额度不足",
                    "请稍后重试，或检查该提供方的账户余额与限流配额。" + suffix, detail);
            case 400, 422 -> new Presented(CODE_BAD_REQUEST, "模型请求被拒绝",
                    "请检查模型名称与请求参数配置。" + suffix, detail);
            default -> status >= 500
                    ? new Presented(CODE_UNAVAILABLE, "模型服务暂时不可用",
                    "请稍后重试；若持续失败，请联系该模型服务的提供方。" + suffix, detail)
                    : new Presented(CODE_FAILED, "模型调用失败",
                    "模型服务返回异常（HTTP " + status + "）。" + suffix, detail);
        };
    }

    /**
     * 提取提供方返回的可读提示：兼容 {@code {"detail":...}}、{@code {"error":{"message":...}}}
     * 与 {@code {"message":...}} 等常见结构；非 JSON 响应体整体截断展示。
     */
    private static String providerHint(String body, ObjectMapper mapper) {
        if (body == null || body.isBlank()) {
            return null;
        }
        String text = null;
        if (mapper != null) {
            try {
                JsonNode node = mapper.readTree(body);
                text = firstText(node, "detail", "message", "msg");
                if (text == null && node != null) {
                    text = firstText(node.path("error"), "message", "detail");
                }
            } catch (Exception ignored) {
                // 非 JSON 响应体按原文截断展示
            }
        }
        if (text == null) {
            text = body;
        }
        String normalized = truncate(singleLine(text), HINT_MAX);
        return normalized.isBlank() ? null : normalized;
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isValueNode() && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        return null;
    }

    private static boolean containsTimeout(Throwable error) {
        Throwable cursor = error;
        for (int i = 0; cursor != null && i < CAUSE_GUARD; i++) {
            String message = cursor.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("timeout on blocking read") || lower.contains("timed out")) {
                    return true;
                }
            }
            if (cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static <T> T find(Throwable error, Class<T> type) {
        Throwable cursor = error;
        for (int i = 0; cursor != null && i < CAUSE_GUARD; i++) {
            if (type.isInstance(cursor)) {
                return type.cast(cursor);
            }
            if (cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    private static String rootMessage(Throwable error) {
        Throwable cursor = error;
        for (int i = 0; cursor.getCause() != null && cursor.getCause() != cursor && i < CAUSE_GUARD; i++) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    private static String singleLine(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }
}
