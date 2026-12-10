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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.common.utils.TokenEstimator;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 模型调用的用量记账与预算预占。
 * <p>
 * 每次 {@link #stream} 订阅前按本次输出上限做一次原子预占，流结束后用上游返回的
 * {@link ChatUsage} 记账（未返回时按上下文与响应文本估算），最后释放预占。
 * 预算不足时不发起真实请求，直接以 {@link LlmQuotaService#QUOTA_EXCEEDED_CODE} 失败。
 * <p>
 * 位于重试包装器外层：一次逻辑调用只预占/记账一次，内部重试不会重复计数。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class AgentXBillingModel implements Model {

    private final Model delegate;
    private final LlmBillingSubject subject;
    private final Long providerId;
    private final String providerName;
    private final String modelName;
    private final LlmQuotaService quotaService;
    private final LlmUsageRecorder usageRecorder;
    private final boolean reserveQuota;

    /**
     * @param reserveQuota 是否做预算预占；压缩等恢复性调用只记账不预占，避免被预算阻断
     */
    public AgentXBillingModel(Model delegate, LlmBillingSubject subject, Long providerId,
                              String providerName, String modelName, LlmQuotaService quotaService,
                              LlmUsageRecorder usageRecorder, boolean reserveQuota) {
        this.delegate = delegate;
        this.subject = subject;
        this.providerId = providerId;
        this.providerName = providerName;
        this.modelName = modelName;
        this.quotaService = quotaService;
        this.usageRecorder = usageRecorder;
        this.reserveQuota = reserveQuota;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.defer(() -> {
            int reserved = reserveTokens(options);
            if (reserveQuota && !quotaService.tryReserve(subject.userId(), reserved)) {
                return Flux.error(new AgentXException(LlmQuotaService.QUOTA_EXCEEDED_CODE,
                        LlmQuotaService.QUOTA_EXCEEDED_MESSAGE));
            }
            AtomicReference<ChatUsage> usage = new AtomicReference<>();
            StringBuilder text = new StringBuilder();
            try {
                return delegate.stream(messages, tools, options)
                        .doOnNext(response -> {
                            ChatUsage chunk = response.getUsage();
                            // 部分提供方末尾会再发一个全 0 的 usage 块，不能覆盖前面真实值
                            if (chunk != null && (chunk.getInputTokens() > 0 || chunk.getOutputTokens() > 0)) {
                                usage.set(chunk);
                            }
                            text.append(textOf(response));
                        })
                        .doOnComplete(() -> record(usage.get(), text.toString(), messages, tools))
                        .doFinally(signal -> release(reserved));
            } catch (RuntimeException e) {
                release(reserved);
                throw e;
            }
        });
    }

    private void release(int reserved) {
        if (reserveQuota) {
            quotaService.releaseReservation(subject.userId(), reserved);
        }
    }

    private void record(ChatUsage usage, String text, List<Msg> messages, List<ToolSchema> tools) {
        try {
            if (usage != null && (usage.getInputTokens() > 0 || usage.getOutputTokens() > 0)) {
                usageRecorder.record(subject, providerId, providerName, modelName,
                        usage.getInputTokens(), usage.getOutputTokens(),
                        usage.getInputTokens() + usage.getOutputTokens(), false);
                return;
            }
            if (text == null || text.isBlank()) {
                return;
            }
            int promptTokens = 0;
            try {
                promptTokens = (int) Math.min(Integer.MAX_VALUE, Math.round(
                        AgentXContextBreakdown.analyze(messages == null ? List.of() : messages, tools).total()));
            } catch (Exception e) {
                log.debug("AgentX 用量估算失败，prompt 按 0 处理: {}", e.getMessage());
            }
            usageRecorder.recordEstimated(subject, providerId, providerName, modelName,
                    promptTokens, TokenEstimator.estimate(text));
        } catch (Exception e) {
            log.warn("AgentX 模型用量记账失败: sessionId={}, reason={}", subject.sessionId(), e.getMessage());
        }
    }

    private static String textOf(ChatResponse response) {
        List<ContentBlock> content = response.getContent();
        if (content == null || content.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : content) {
            if (block instanceof TextBlock textBlock && textBlock.getText() != null) {
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }

    private static int reserveTokens(GenerateOptions options) {
        if (options == null) {
            return 0;
        }
        Integer value = options.getMaxCompletionTokens() != null && options.getMaxCompletionTokens() > 0
                ? options.getMaxCompletionTokens() : options.getMaxTokens();
        return value == null || value <= 0 ? 0 : value;
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public int getContextWindowSize() {
        return delegate.getContextWindowSize();
    }
}
