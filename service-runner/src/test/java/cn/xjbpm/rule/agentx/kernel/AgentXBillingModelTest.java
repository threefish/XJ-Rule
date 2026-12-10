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
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.AdditionalMatchers.gt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 计费包装器：真实 usage 记账、估算兜底、预算拒绝不发起请求、预留一定释放。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXBillingModelTest {

    private static final Long PROVIDER_ID = 7L;
    private static final String PROVIDER_NAME = "prov";
    private static final String MODEL_NAME = "gpt-test";

    private LlmQuotaService quotaService;
    private LlmUsageRecorder usageRecorder;
    private Model delegate;
    private LlmBillingSubject subject;

    @BeforeEach
    void setUp() {
        quotaService = mock(LlmQuotaService.class);
        usageRecorder = mock(LlmUsageRecorder.class);
        delegate = mock(Model.class);
        subject = new LlmBillingSubject("u1", LlmUsageSource.CHAT, "s1", null, null);
    }

    @Test
    void recordsUpstreamUsageAndReleasesReservation() {
        when(quotaService.tryReserve("u1", 128)).thenReturn(true);
        when(delegate.stream(any(), any(), any())).thenReturn(Flux.just(response("hello", 10, 5)));

        billing(true).stream(List.of(user("你好")), List.of(), options(128)).blockLast();

        verify(usageRecorder).record(subject, PROVIDER_ID, PROVIDER_NAME, MODEL_NAME, 10, 5, 15, false);
        verify(quotaService).releaseReservation("u1", 128);
        verify(usageRecorder, never()).recordEstimated(any(), any(), any(), any(), anyInt(), anyInt());
    }

    @Test
    void estimatesWhenUpstreamUsageMissing() {
        when(quotaService.tryReserve("u1", 0)).thenReturn(true);
        when(delegate.stream(any(), any(), any())).thenReturn(Flux.just(response("估算这段文本", 0, 0)));

        billing(true).stream(List.of(user("你好")), List.of(), null).blockLast();

        verify(usageRecorder).recordEstimated(eq(subject), eq(PROVIDER_ID), eq(PROVIDER_NAME),
                eq(MODEL_NAME), anyInt(), gt(0));
        verify(quotaService).releaseReservation("u1", 0);
    }

    @Test
    void zeroUsageTrailingChunkDoesNotOverrideRealUsage() {
        when(quotaService.tryReserve("u1", 0)).thenReturn(true);
        when(delegate.stream(any(), any(), any()))
                .thenReturn(Flux.just(response("hello", 10, 5), response("", 0, 0)));

        billing(true).stream(List.of(user("你好")), List.of(), null).blockLast();

        verify(usageRecorder).record(subject, PROVIDER_ID, PROVIDER_NAME, MODEL_NAME, 10, 5, 15, false);
    }

    @Test
    void quotaRejectionFailsWithoutCallingDelegate() {
        when(quotaService.tryReserve("u1", 0)).thenReturn(false);

        AgentXException error = assertThrows(AgentXException.class,
                () -> billing(true).stream(List.of(user("你好")), List.of(), null).blockLast());

        assertEquals(LlmQuotaService.QUOTA_EXCEEDED_CODE, error.getCode());
        verifyNoInteractions(delegate);
        verify(quotaService, never()).releaseReservation(any(), anyInt());
    }

    @Test
    void reserveQuotaDisabledStillRecordsUsage() {
        when(delegate.stream(any(), any(), any())).thenReturn(Flux.just(response("hello", 10, 5)));

        billing(false).stream(List.of(user("你好")), List.of(), options(64)).blockLast();

        verify(quotaService, never()).tryReserve(any(), anyInt());
        verify(quotaService, never()).releaseReservation(any(), anyInt());
        verify(usageRecorder).record(subject, PROVIDER_ID, PROVIDER_NAME, MODEL_NAME, 10, 5, 15, false);
    }

    @Test
    void releasesReservationOnStreamError() {
        when(quotaService.tryReserve("u1", 128)).thenReturn(true);
        when(delegate.stream(any(), any(), any())).thenReturn(Flux.error(new IllegalStateException("boom")));

        assertThrows(IllegalStateException.class,
                () -> billing(true).stream(List.of(user("你好")), List.of(), options(128)).blockLast());

        verify(quotaService).releaseReservation("u1", 128);
        verify(usageRecorder, never()).record(any(), any(), any(), any(),
                anyInt(), anyInt(), anyInt(), eq(false));
    }

    private AgentXBillingModel billing(boolean reserveQuota) {
        return new AgentXBillingModel(delegate, subject, PROVIDER_ID, PROVIDER_NAME, MODEL_NAME,
                quotaService, usageRecorder, reserveQuota);
    }

    private static Msg user(String text) {
        return Msg.builder()
                .role(MsgRole.USER)
                .content(List.of(TextBlock.builder().text(text).build()))
                .build();
    }

    private static GenerateOptions options(int maxCompletionTokens) {
        return GenerateOptions.builder().maxCompletionTokens(maxCompletionTokens).build();
    }

    private static ChatResponse response(String text, int inputTokens, int outputTokens) {
        ChatResponse.Builder builder = ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(text).build()))
                .finishReason("stop");
        if (inputTokens > 0 || outputTokens > 0) {
            builder.usage(new ChatUsage(inputTokens, outputTokens, 0.01));
        }
        return builder.build();
    }
}
