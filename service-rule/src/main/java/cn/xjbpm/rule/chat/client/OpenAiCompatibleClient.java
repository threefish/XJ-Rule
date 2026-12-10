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

package cn.xjbpm.rule.chat.client;

import cn.xjbpm.rule.chat.dto.OpenAiChatRequest;
import cn.xjbpm.rule.chat.dto.OpenAiChatResponse;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.common.utils.TokenEstimator;
import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.service.config.SysConfigChangedEvent;
import cn.xjbpm.rule.constant.HttpHeaders;
import cn.xjbpm.rule.utils.FileMimeTypes;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/**
 * OpenAI 兼容 API 客户端
 * <p>
 * 支持 SSE 流式调用 /v1/chat/completions，处理 content 和 tool_calls 的增量聚合。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenAiCompatibleClient {

    private final EgressPolicy egressPolicy;

    private final LlmProperties llmProperties;

    /**
     * 连接超时在构建时固定，配置变更后整体替换；旧客户端上的在途请求继续完成
     */
    private volatile HttpClient httpClient;

    @PostConstruct
    void initHttpClient() {
        rebuildHttpClient();
    }

    @EventListener
    public void onConfigChanged(SysConfigChangedEvent event) {
        if (event.keys().contains("service.llm.connect-timeout-seconds")) {
            rebuildHttpClient();
            log.info("LLM 连接超时配置变更，已重建 HttpClient: {}s", llmProperties.getConnectTimeoutSeconds());
        }
    }

    private void rebuildHttpClient() {
        httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(llmProperties.getConnectTimeoutSeconds()))
                .build();
    }

    /**
     * 流式回调接口
     */
    public interface StreamCallback {
        default void onReasoningDelta(String content) {}

        void onContentDelta(String content);

        void onToolCallComplete(AggregatedToolCall toolCall);

        /**
         * 发送前对本次请求体做的 token 估算，含消息与工具 schema。
         */
        default void onEstimatedRequestTokens(int tokens) {}

        /**
         * LLM 响应的真实用量；网关未返回 usage 时不会回调。
         */
        default void onUsage(OpenAiChatResponse.Usage usage) {}

        void onComplete(String finishReason);

        void onError(Throwable error);

        /**
         * HTTP 响应流已建立，提供 InputStream 引用以便调用方在需要时从外部关闭流。
         */
        default void onStreamStarted(InputStream inputStream) {}
    }

    /**
     * 聚合后的工具调用
     */
    public record AggregatedToolCall(String id, String type, String name, String arguments) {

        public Map<String, Object> parsedArguments() {
            try {
                return JsonUtils.json2Obj(arguments, Map.class);
            } catch (Exception e) {
                log.warn("解析工具参数失败: {}", LogMaskUtils.maskAndAbbreviate(arguments, 500), e);
                return Map.of("_parseError",
                        "工具参数 JSON 解析失败（通常是响应超出输出长度限制被截断，请精简参数内容后重试）: " + e.getMessage());
            }
        }
    }

    /**
     * 流式聊天完成请求
     */
    public void streamChatCompletion(
            String baseUrl, String apiKey, String model,
            List<OpenAiChatRequest.ChatMessage> messages,
            List<OpenAiChatRequest.ToolDefinition> tools,
            Double temperature, Integer maxTokens,
            StreamCallback callback) {

        try {
            egressPolicy.checkLlm(baseUrl);
            String base = baseUrl.replaceAll("/+$", "");
            String url = base.endsWith("/v1") ? base + "/chat/completions" : base + "/v1/chat/completions";

            String jsonBody = JsonUtils.obj2Json(buildStreamBody(model, messages, tools, temperature, maxTokens, true));
            int estimatedTokens = TokenEstimator.estimate(jsonBody);
            log.info("请求 AI API: {} model={}, 消息数={}, 工具数={}, 请求体估算 token={}",
                    LogMaskUtils.maskUrl(url), model, messages.size(), tools != null ? tools.size() : 0, estimatedTokens);
            callback.onEstimatedRequestTokens(estimatedTokens);

            HttpResponse<InputStream> response = postStreamRequest(url, apiKey, jsonBody);

            if (response.statusCode() != 200) {
                String errorBody = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
                if (response.statusCode() == 400 && errorBody.contains("stream_options")) {
                    // 不认识 stream_options 的网关会直接 400，去掉用量采集退化为纯估算口径
                    log.warn("AI 网关拒绝 stream_options，改用不带 usage 采集的请求重试: statusCode={}, body={}",
                            response.statusCode(), abbreviateError(errorBody));
                    jsonBody = JsonUtils.obj2Json(buildStreamBody(model, messages, tools, temperature, maxTokens, false));
                    response = postStreamRequest(url, apiKey, jsonBody);
                    if (response.statusCode() != 200) {
                        errorBody = new String(response.body().readAllBytes(), StandardCharsets.UTF_8);
                    }
                }
                if (response.statusCode() != 200) {
                    log.error("AI API 返回错误: statusCode={}, body={}", response.statusCode(), abbreviateError(errorBody));
                    callback.onError(new AiApiException(response.statusCode(), "AI API 返回 " + response.statusCode() + ": " + errorBody));
                    return;
                }
            }
            log.debug("AI API 响应状态: {}", response.statusCode());

            callback.onStreamStarted(response.body());
            readStream(response.body(), callback);

        } catch (Exception e) {
            log.error("AI API 调用异常", e);
            callback.onError(new AiApiException("AI API 调用异常: " + e.getMessage(), e));
        }
    }

    private Map<String, Object> buildStreamBody(
            String model,
            List<OpenAiChatRequest.ChatMessage> messages,
            List<OpenAiChatRequest.ToolDefinition> tools,
            Double temperature, Integer maxTokens,
            boolean includeUsage) {

        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", true);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
        }
        if (temperature != null) {
            body.put("temperature", temperature);
        }
        if (maxTokens != null) {
            body.put("max_tokens", maxTokens);
        }
        if (includeUsage) {
            // 不声明则流式响应不带 usage，真实上下文占用无从得知
            body.put("stream_options", Map.of("include_usage", true));
        }
        return body;
    }

    private HttpResponse<InputStream> postStreamRequest(String url, String apiKey, String jsonBody)
            throws java.io.IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON)
                .header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    /**
     * 读取 SSE 流。
     * <p>
     * 使用独立读取线程 + BlockingQueue：读取线程只负责拉取行，主循环逐行消费，
     * 便于调用方通过关闭 InputStream 强制终止。空闲判定不在这里做——Agent 侧按
     * 「是否有思考/响应内容」统一看门狗，覆盖建连、首 token 与流式全过程。
     */
    void readStream(InputStream inputStream, StreamCallback callback) throws java.io.IOException {
        BlockingQueue<Optional<String>> lineQueue = new LinkedBlockingQueue<>();

        Thread readerThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    lineQueue.put(Optional.of(line));
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                // Stream closed or read error — expected when caller closes the stream
            } finally {
                try {
                    lineQueue.put(Optional.empty());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "llm-stream-reader");
        readerThread.setDaemon(true);
        readerThread.start();

        List<StreamToolCallAccumulator> toolCallAccumulators = new ArrayList<>();
        OpenAiChatResponse.Usage usage = null;
        String finishReason = null;
        boolean sawOutput = false;
        StringBuilder rawSample = new StringBuilder();

        while (true) {
            Optional<String> lineOpt;
            try {
                lineOpt = lineQueue.take();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                log.warn("流式读取被中断");
                closeQuietly(inputStream, readerThread);
                return;
            }

            if (lineOpt.isEmpty()) {
                break;
            }

            String line = lineOpt.get();
            appendRawSample(rawSample, line);
            if (!line.startsWith("data: ")) {
                continue;
            }
            String data = line.substring(6).trim();
            if ("[DONE]".equals(data)) {
                break;
            }
            try {
                OpenAiChatResponse chunk = JsonUtils.json2Obj(data, OpenAiChatResponse.class);
                if (chunk.getError() != null) {
                    UpstreamError upstreamError = toUpstreamError(chunk.getError(), data);
                    log.error("AI 网关在流中返回错误: {}, 上游状态码={}",
                            upstreamError.message(), upstreamError.status());
                    closeQuietly(inputStream, readerThread);
                    callback.onError(upstreamError.toException());
                    return;
                }
                if (chunk.getUsage() != null) {
                    usage = chunk.getUsage();
                }
                if (chunk.getChoices() == null || chunk.getChoices().isEmpty()) {
                    continue;
                }
                OpenAiChatResponse.Choice choice = chunk.getChoices().get(0);
                if (choice.getFinishReason() != null) {
                    finishReason = choice.getFinishReason();
                    if (usage != null) {
                        break;
                    }
                }
                OpenAiChatResponse.Message delta = choice.getDelta();
                if (delta == null) {
                    continue;
                }

                if (delta.getContent() != null && !delta.getContent().isEmpty()) {
                    sawOutput = true;
                    callback.onContentDelta(delta.getContent());
                }

                if (delta.getReasoningContent() != null && !delta.getReasoningContent().isEmpty()) {
                    sawOutput = true;
                    callback.onReasoningDelta(delta.getReasoningContent());
                }

                if (delta.getToolCalls() != null) {
                    sawOutput = true;
                    for (var tc : delta.getToolCalls()) {
                        accumulateToolCall(toolCallAccumulators, tc);
                    }
                }
            } catch (Exception e) {
                log.warn("解析 SSE 数据失败: {}", data, e);
            }
        }

        closeQuietly(inputStream, readerThread);

        // 网关可能以 HTTP 200 + 非 SSE 错误体/纯错误 chunk 结束，不识别就会退化成“空响应”，
        // 让真正的限流、上游不可用等原因被完全掩盖
        if (!sawOutput && finishReason == null) {
            UpstreamError upstreamError = extractUpstreamError(rawSample.toString());
            if (upstreamError != null) {
                log.error("AI 网关返回错误（HTTP 200 但无有效流数据）: {}, 上游状态码={}",
                        upstreamError.message(), upstreamError.status());
                callback.onError(upstreamError.toException());
                return;
            }
            String sample = rawSample.toString().strip();
            log.warn("AI 流式响应为空：未收到内容、工具调用或 finish_reason，原始响应片段: {}",
                    sample.isEmpty() ? "(空响应体)" : abbreviateError(sample));
        }

        completeToolCalls(toolCallAccumulators, finishReason, callback);
        if (usage != null) {
            log.info("AI API 真实用量: prompt={}, completion={}, total={}",
                    usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens());
            callback.onUsage(usage);
        } else {
            log.info("AI API 未返回 usage，上下文占用退化为估算口径");
        }
        // 不伪造 finish_reason：缺失时上层能区分“上游正常输出但没给原因”与“完全是空响应”
        callback.onComplete(finishReason);
    }

    private static final int RAW_SAMPLE_LIMIT = 1000;

    private static void appendRawSample(StringBuilder sample, String line) {
        if (sample.length() >= RAW_SAMPLE_LIMIT) {
            return;
        }
        sample.append(line).append('\n');
    }

    /**
     * 从非 SSE 响应体或未被解析的原始行中提取上游错误信息；不是错误返回 null。
     */
    private static UpstreamError extractUpstreamError(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                OpenAiChatResponse parsed = JsonUtils.json2Obj(trimmed, OpenAiChatResponse.class);
                if (parsed.getError() != null) {
                    return toUpstreamError(parsed.getError(), trimmed);
                }
            } catch (Exception ignored) {
                // 截断的 JSON 走下面的关键字兜底
            }
        }
        return trimmed.contains("\"error\"") ? new UpstreamError(abbreviateError(trimmed), parseStatus(trimmed)) : null;
    }

    private static UpstreamError toUpstreamError(OpenAiChatResponse.Error error, String raw) {
        return new UpstreamError(gatewayErrorMessage(error, raw), upstreamStatusCode(error));
    }

    private static String gatewayErrorMessage(OpenAiChatResponse.Error error, String raw) {
        StringBuilder sb = new StringBuilder();
        if (error.getMessage() != null && !error.getMessage().isBlank()) {
            sb.append(error.getMessage().trim());
        }
        if (error.getCode() != null && !error.getCode().isBlank()) {
            sb.append(" (code=").append(error.getCode().trim()).append(')');
        }
        if (error.getType() != null && !error.getType().isBlank()) {
            sb.append(" [").append(error.getType().trim()).append(']');
        }
        return sb.isEmpty() ? abbreviateError(raw) : sb.toString();
    }

    /**
     * 上游状态码：聚合网关通常把上游的 4xx/5xx 塞进 message/code 里（如“上游返回 403”）。
     * 解析出来用于决定是否重试——403 这类确定性拒绝重试 5 次只会白等 25 秒。
     */
    private static int upstreamStatusCode(OpenAiChatResponse.Error error) {
        Integer byCode = parseStatus(error.getCode());
        if (byCode != null) {
            return byCode;
        }
        Integer byMessage = parseStatus(error.getMessage());
        return byMessage != null ? byMessage : 502;
    }

    private static final java.util.regex.Pattern HTTP_STATUS =
            java.util.regex.Pattern.compile("(?<![0-9])([45][0-9]{2})(?![0-9])");

    private static Integer parseStatus(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = HTTP_STATUS.matcher(text);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
    }

    private static String upstreamHint(int status) {
        return switch (status) {
            case 401, 403 -> "（上游拒绝访问：通常是该渠道未授权此模型或请求被网关拦截，请联系管理员检查渠道配置）";
            case 429 -> "（上游限流，请稍后重试）";
            default -> "";
        };
    }

    private record UpstreamError(String message, int status) {

        AiApiException toException() {
            return new AiApiException(status, "AI 网关返回错误: " + message + upstreamHint(status));
        }
    }

    private void closeQuietly(InputStream inputStream, Thread readerThread) {
        try {
            inputStream.close();
        } catch (Exception ignored) {
        }
        readerThread.interrupt();
    }

    private void accumulateToolCall(List<StreamToolCallAccumulator> accumulators,
                                    OpenAiChatResponse.ToolCall tc) {
        int index = tc.getIndex();
        while (accumulators.size() <= index) {
            accumulators.add(new StreamToolCallAccumulator());
        }
        StreamToolCallAccumulator acc = accumulators.get(index);
        if (tc.getId() != null) {
            acc.id = tc.getId();
        }
        if (tc.getType() != null) {
            acc.type = tc.getType();
        }
        if (tc.getFunction() != null) {
            if (tc.getFunction().getName() != null) {
                acc.name = tc.getFunction().getName();
            }
            if (tc.getFunction().getArguments() != null) {
                acc.arguments.append(tc.getFunction().getArguments());
            }
        }
    }

    private void completeToolCalls(List<StreamToolCallAccumulator> accumulators,
                                   String finishReason,
                                   StreamCallback callback) {
        if ("length".equals(finishReason) && !accumulators.isEmpty()) {
            log.warn("AI 响应因超出输出长度限制被截断（finishReason=length），共 {} 个工具调用，参数可能不完整", accumulators.size());
        }
        // 部分网关/本地模型不返回 tool_call id（空串）或跨调用复用同一 id，
        // 空id会导致前端按id回填tool_result时命中所有工具块、按id去重时误删块，
        // 因此对空id/重复id统一生成唯一id兜底
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        for (StreamToolCallAccumulator acc : accumulators) {
            if (acc.name == null) {
                continue;
            }
            String id = acc.id;
            if (id == null || id.isBlank() || !seenIds.add(id)) {
                id = "call_" + java.util.UUID.randomUUID();
            }
            callback.onToolCallComplete(new AggregatedToolCall(
                    id, acc.type != null ? acc.type : "function",
                    acc.name, acc.arguments.toString()));
        }
        accumulators.clear();
    }

    private static class StreamToolCallAccumulator {
        String id;
        String type;
        String name;
        StringBuilder arguments = new StringBuilder();
    }

    /**
     * 非流式聊天完成请求，用于内部子调用（如 Model-as-Tool）
     */
    public String chatCompletion(
            String baseUrl, String apiKey, String model,
            List<OpenAiChatRequest.ChatMessage> messages) {
        return chatCompletion(baseUrl, apiKey, model, messages, llmProperties.getRequestTimeoutSeconds());
    }

    /**
     * 非流式聊天完成请求（可指定硬超时）。
     */
    public String chatCompletion(
            String baseUrl, String apiKey, String model,
            List<OpenAiChatRequest.ChatMessage> messages, long timeoutSeconds) {
        return chatCompletionWithUsage(baseUrl, apiKey, model, messages, null, timeoutSeconds).content();
    }

    /**
     * 非流式聊天完成请求，返回内容与上游 usage，用于内部调用的成本记账。
     */
    public ChatCompletionResult chatCompletionWithUsage(
            String baseUrl, String apiKey, String model,
            List<OpenAiChatRequest.ChatMessage> messages, Integer maxTokens) {
        return chatCompletionWithUsage(baseUrl, apiKey, model, messages, maxTokens,
                llmProperties.getInternalRequestTimeoutSeconds());
    }

    /**
     * 非流式聊天完成请求（可指定输出上限与硬超时）。
     * <p>
     * 使用 sendAsync + Future.get(timeout) 覆盖整个请求-响应周期（含响应体读取），
     * 避免 HttpRequest.timeout 仅约束到响应头、服务端悬挂响应体时无限阻塞的问题。
     * 超时或线程被中断时取消底层请求并返回错误串，调用线程得以释放。
     * 失败时 content 为面向用户的错误串、usage 为 null。
     */
    public ChatCompletionResult chatCompletionWithUsage(
            String baseUrl, String apiKey, String model,
            List<OpenAiChatRequest.ChatMessage> messages, Integer maxTokens, long timeoutSeconds) {

        try {
            egressPolicy.checkLlm(baseUrl);
            String base = baseUrl.replaceAll("/+$", "");
            String url = base.endsWith("/v1") ? base + "/chat/completions" : base + "/v1/chat/completions";

            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", messages);
            body.put("stream", false);
            if (maxTokens != null) {
                body.put("max_tokens", maxTokens);
            }

            String jsonBody = JsonUtils.obj2Json(body);
            log.info("非流式 AI API 调用: {} model={}, 消息数={}, 超时={}s", url, model, messages.size(), timeoutSeconds);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON)
                    .header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            java.util.concurrent.CompletableFuture<HttpResponse<String>> future =
                    httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());

            HttpResponse<String> response;
            try {
                response = future.get(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                future.cancel(true);
                log.error("非流式 AI API 调用超时({}s): {} model={}", timeoutSeconds, url, model);
                return new ChatCompletionResult("AI API 调用超时（" + timeoutSeconds + "秒）", null, null, true);
            } catch (InterruptedException ie) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                log.warn("非流式 AI API 调用被中断: {} model={}", url, model);
                return new ChatCompletionResult("AI API 调用被中断", null, null, true);
            } catch (java.util.concurrent.ExecutionException ee) {
                Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                log.error("非流式 AI API 调用失败: {}", cause.getMessage());
                return new ChatCompletionResult("AI API 调用异常: " + cause.getMessage(), null, null, true);
            }

            if (response.statusCode() != 200) {
                log.error("非流式 AI API 返回错误: statusCode={}, body={}", response.statusCode(), abbreviateError(response.body()));
                return new ChatCompletionResult("AI API 错误 (" + response.statusCode() + "): "
                        + abbreviateError(response.body()), null, null, true);
            }

            OpenAiChatResponse result = JsonUtils.json2Obj(response.body(), OpenAiChatResponse.class);
            if (result.getError() != null && result.getError().getMessage() != null
                    && !result.getError().getMessage().isBlank()) {
                log.error("非流式 AI API 返回错误对象: {}", result.getError().getMessage());
                return new ChatCompletionResult("AI API 错误: " + result.getError().getMessage(),
                        result.getUsage(), null, true);
            }
            if (result.getChoices() != null && !result.getChoices().isEmpty()) {
                var choice = result.getChoices().get(0);
                var message = choice.getMessage();
                String finishReason = choice.getFinishReason();
                String content = message == null ? null : message.getContent();
                if (content != null && !content.isBlank()) {
                    return new ChatCompletionResult(content, result.getUsage(), finishReason, false);
                }
                // 空正文不能当成功：推理模型会把 max_tokens 预算耗在 reasoning_content 上，
                // 只给空 content + finish_reason=length；不解析就会退化成无信息的失败
                String reasoning = message == null ? null : message.getReasoningContent();
                String reason;
                if ("length".equals(finishReason)) {
                    reason = "AI 未返回有效内容（finish_reason=length）：输出预算被推理内容占满或内容被截断"
                            + (reasoning != null && !reasoning.isBlank()
                            ? "，推理内容 " + reasoning.length() + " 字符" : "");
                } else if ("content_filter".equals(finishReason)) {
                    reason = "AI 未返回有效内容（finish_reason=content_filter）：输出被内容安全策略拦截";
                } else if (reasoning != null && !reasoning.isBlank()) {
                    reason = "AI 未返回有效内容（finish_reason=" + finishReason
                            + "）：仅返回了推理内容，正文为空";
                } else if (finishReason != null) {
                    reason = "AI 未返回有效内容（finish_reason=" + finishReason + "）";
                } else {
                    reason = "AI 未返回有效内容（上游未返回正文与 finish_reason）";
                }
                log.warn("非流式 AI API 返回空正文: finish_reason={}, reasoning长度={}, body={}",
                        finishReason, reasoning == null ? 0 : reasoning.length(),
                        abbreviateError(response.body()));
                return new ChatCompletionResult(reason, result.getUsage(), finishReason, true);
            }
            return new ChatCompletionResult("AI 未返回有效内容（上游响应中没有 choices）",
                    result.getUsage(), null, true);

        } catch (Exception e) {
            log.error("非流式 AI API 调用异常", e);
            return new ChatCompletionResult("AI API 调用异常: " + e.getMessage(), null, null, true);
        }
    }

    /**
     * 非流式调用结果；usage 仅在上游返回时非空。
     * error=true 表示 content 是失败原因而非模型输出；truncated 表示正常输出被输出长度限制截断。
     */
    public record ChatCompletionResult(String content, OpenAiChatResponse.Usage usage,
                                       String finishReason, boolean error) {

        public ChatCompletionResult(String content, OpenAiChatResponse.Usage usage) {
            this(content, usage, null, false);
        }

        public boolean truncated() {
            return !error && "length".equals(finishReason);
        }
    }

    /**
     * 调用 Embedding API，返回向量数组
     *
     * @param baseUrl API 基础 URL
     * @param apiKey  API Key
     * @param model   Embedding 模型名称
     * @param input   输入文本（单条或列表）
     * @return 向量列表，每个元素是一个 float 数组
     */
    public List<float[]> embeddings(String baseUrl, String apiKey, String model, Object input) {
        egressPolicy.checkLlm(baseUrl);
        try {
            String base = baseUrl.replaceAll("/+$", "");
            String url = base.endsWith("/v1") ? base + "/embeddings" : base + "/v1/embeddings";

            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("model", model);
            body.put("input", input);

            String jsonBody = JsonUtils.obj2Json(body);
            log.debug("Embedding API 调用: {} model={}", url, model);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header(HttpHeaders.CONTENT_TYPE, FileMimeTypes.JSON)
                    .header(HttpHeaders.AUTHORIZATION, HttpHeaders.BEARER_PREFIX + apiKey)
                    .timeout(java.time.Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != 200) {
                log.error("Embedding API 返回错误: statusCode={}, body={}", response.statusCode(), abbreviateError(response.body()));
                throw new RuntimeException("Embedding API 返回 " + response.statusCode() + ": " + abbreviateError(response.body()));
            }

            Map<String, Object> result = JsonUtils.json2Obj(response.body(), Map.class);
            List<Map<String, Object>> data = (List<Map<String, Object>>) result.get("data");
            if (data == null || data.isEmpty()) {
                throw new RuntimeException("Embedding API 未返回数据");
            }

            // 按 index 排序
            data.sort((a, b) -> {
                int ia = ((Number) a.get("index")).intValue();
                int ib = ((Number) b.get("index")).intValue();
                return Integer.compare(ia, ib);
            });

            List<float[]> embeddings = new ArrayList<>();
            for (Map<String, Object> item : data) {
                List<Number> vec = (List<Number>) item.get("embedding");
                float[] arr = new float[vec.size()];
                for (int i = 0; i < vec.size(); i++) {
                    arr[i] = vec.get(i).floatValue();
                }
                embeddings.add(arr);
            }
            log.debug("Embedding API 返回 {} 个向量，维度 {}", embeddings.size(), embeddings.get(0).length);
            return embeddings;

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("Embedding API 调用异常", e);
            throw new RuntimeException("Embedding API 调用异常: " + e.getMessage(), e);
        }
    }

    /**
     * 单条文本的 Embedding
     */
    public float[] embedding(String baseUrl, String apiKey, String model, String text) {
        List<float[]> result = embeddings(baseUrl, apiKey, model, text);
        return result.get(0);
    }

    /**
     * 上游错误体可能回显请求片段，日志与异常里统一脱敏并截断
     */
    private static String abbreviateError(String body) {
        return LogMaskUtils.maskAndAbbreviate(body, 800);
    }
}
