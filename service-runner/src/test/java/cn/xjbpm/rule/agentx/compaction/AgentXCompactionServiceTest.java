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

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXModelFactory;
import cn.xjbpm.rule.agentx.session.AgentXMessageService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmQuotaService;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 压缩口径：保留尾部之外的区间被摘要替代，压缩边界回标投影行，事件与摘要行同一份元数据。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXCompactionServiceTest {

    private static final String SUMMARY_TEXT = "## 会话目标\n无\n\n## 待办与下一步\n继续";

    private AgentXProperties properties;
    private AgentXModelFactory modelFactory;
    private AgentXMessageService messageService;
    private AgentXSessionService sessionService;
    private AgentXEventPublisher publisher;
    private LlmQuotaService quotaService;
    private LlmUsageRecorder usageRecorder;
    private ScriptedModel model;
    private AgentXCompactionService service;

    @BeforeEach
    void setUp() {
        properties = new AgentXProperties();
        properties.getCompaction().setKeepMessages(2);
        properties.getCompaction().setManualKeepMessages(2);
        model = new ScriptedModel(SUMMARY_TEXT);
        modelFactory = mock(AgentXModelFactory.class);
        when(modelFactory.create(any(AgentXSessionEntity.class))).thenReturn(model);
        when(modelFactory.contextWindow(any(AgentXSessionEntity.class))).thenReturn(128000);
        messageService = mock(AgentXMessageService.class);
        AgentXMessageEntity entity = new AgentXMessageEntity();
        entity.setId(99L);
        when(messageService.appendSummary(anyString(), anyString(), anyString(), anyString())).thenReturn(entity);
        sessionService = mock(AgentXSessionService.class);
        when(sessionService.require("s1")).thenAnswer(invocation -> session());
        publisher = mock(AgentXEventPublisher.class);
        quotaService = mock(LlmQuotaService.class);
        usageRecorder = mock(LlmUsageRecorder.class);
        service = new AgentXCompactionService(properties, modelFactory, messageService, sessionService,
                publisher, new ObjectMapper(), quotaService, usageRecorder);
    }

    @Test
    void skipsWhenConversationFitsInKeptTail() {
        AgentXCompactionService.Outcome outcome = service
                .compact(session(), "t1", null, messages(2), List.of(), 2, 1.0, "auto", 1)
                .block();

        assertNotNull(outcome);
        assertFalse(outcome.present());
        assertEquals(0, model.calls.get());
        verifyNoInteractions(messageService);
        verify(publisher, never()).emit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void summarizesPrefixAndPersistsBoundary() throws Exception {
        AgentXCompactionService.Outcome outcome = service
                .compact(session(), "t1", null, withSystem(messages(6)), List.of(), 2, 1.0, "auto", 2)
                .block();

        assertNotNull(outcome);
        assertTrue(outcome.present());
        assertEquals(SUMMARY_TEXT, outcome.summary());
        assertEquals("99", outcome.summaryId());
        assertEquals(4L, outcome.lastCompressedId());
        assertEquals(List.of(1L, 2L, 3L, 4L), outcome.compressedIds());
        assertEquals(4, outcome.historyMessages());
        assertTrue(outcome.contextAfter() > 0);
        assertEquals(3, outcome.compacted().size(), "摘要 + 保留的 2 条尾部");
        assertEquals(MsgRole.USER, outcome.compacted().get(0).getRole());

        verify(messageService).markCompressedBefore("s1", 4L);
        ArgumentCaptor<String> summaryCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> blocksCaptor = ArgumentCaptor.forClass(String.class);
        verify(messageService).appendSummary(eq("s1"), eq("t1"), summaryCaptor.capture(), blocksCaptor.capture());
        assertEquals(SUMMARY_TEXT, summaryCaptor.getValue());
        JsonNode blocks = new ObjectMapper().readTree(blocksCaptor.getValue());
        assertEquals("summary", blocks.path("type").asText());
        assertEquals("auto", blocks.path("trigger").asText());
        assertEquals(2, blocks.path("iteration").asInt());
        assertEquals(4L, blocks.path("lastCompressedId").asLong());
        assertEquals(4, blocks.path("compressedCount").asInt());
        assertTrue(blocks.path("contextAfter").asLong() > 0);
        assertEquals(128000, blocks.path("contextWindow").asInt());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(publisher).emit(eq("s1"), eq("t1"), eq(AgentXEventType.CONTEXT_COMPRESSED), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        assertEquals("auto", payload.get("trigger"));
        assertEquals(4L, payload.get("lastCompressedId"));
        assertEquals(4, payload.get("messagesCompressed"));
        assertEquals(List.of("1", "2", "3", "4"), payload.get("compressedIds"));
        assertEquals("99", payload.get("summaryId"));
        assertTrue(((Number) payload.get("contextAfter")).longValue() > 0);
    }

    @Test
    void commitVetoDiscardsProjection() {
        AgentXCompactionService.Outcome outcome = service
                .compact(session(), "t1", null, messages(6), List.of(), 2, 1.0, "manual", null,
                        compacted -> false)
                .block();

        assertNotNull(outcome);
        assertFalse(outcome.present());
        verifyNoInteractions(messageService);
        verify(publisher, never()).emit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void commitAcceptedPersistsOnce() {
        AtomicInteger commits = new AtomicInteger();
        AgentXCompactionService.Outcome outcome = service
                .compact(session(), "t1", null, messages(6), List.of(), 2, 1.0, "manual", null,
                        compacted -> {
                            commits.incrementAndGet();
                            return true;
                        })
                .block();

        assertNotNull(outcome);
        assertTrue(outcome.present());
        assertEquals(1, commits.get());
        verify(messageService).markCompressedBefore("s1", 4L);
    }

    @Test
    void calibrationFactorClampsToOneToThree() {
        AgentXSessionEntity session = session();
        session.setContextCalibration(null);
        assertEquals(1.0, service.factor(session));
        session.setContextCalibration(0.4);
        assertEquals(1.0, service.factor(session));
        session.setContextCalibration(2.5);
        assertEquals(2.5, service.factor(session));
        session.setContextCalibration(9.0);
        assertEquals(3.0, service.factor(session));
    }

    @Test
    void windowFallsBackWhenModelWindowUnknown() {
        when(modelFactory.contextWindow(any(AgentXSessionEntity.class))).thenReturn(0);
        assertEquals(128000, service.window(session()));

        properties.getCompaction().setFallbackWindow(64000);
        assertEquals(64000, service.window(session()));
    }

    @Test
    void configuredWindowDistinguishesUnsetFromFallback() {
        AgentXSessionEntity session = session();
        when(modelFactory.contextWindow(session)).thenReturn(0);
        assertEquals(0, service.configuredWindow(session));
        assertFalse(service.hasConfiguredWindow(session), "未配置窗口不启用比例压缩");
        assertEquals(128000, service.window(session), "兜底窗口只用于展示");

        when(modelFactory.contextWindow(session)).thenReturn(200000);
        assertEquals(200000, service.configuredWindow(session));
        assertTrue(service.hasConfiguredWindow(session));
    }

    @Test
    void turnThresholdDefaultsToTwentyFive() {
        assertEquals(25, service.turnThreshold());
        properties.getCompaction().setTurnThreshold(20);
        assertEquals(20, service.turnThreshold());
        properties.getCompaction().setTurnThreshold(0);
        assertEquals(2, service.turnThreshold());
    }

    @Test
    void learnedWindowOverridesConfiguredWindow() {
        AgentXSessionEntity session = session();
        session.setLearnedContextWindow(64000);
        assertEquals(64000, service.window(session));

        session.setLearnedContextWindow(9_000_000);
        assertEquals(AgentXSessionService.MAX_LEARNED_WINDOW, service.window(session),
                "学习值超出合理区间按上限收敛");
    }

    @Test
    void observeSuccessfulCallRaisesWindowOnlyWhenUsageExceedsIt() {
        AgentXSessionEntity session = session();
        when(sessionService.require("s1")).thenReturn(session);

        assertEquals(128000, service.observeSuccessfulCall("s1", 100000, 5000));
        verify(sessionService, never()).saveLearnedWindow(anyString(), anyInt());

        assertEquals(150000, service.observeSuccessfulCall("s1", 140000, 10000));
        verify(sessionService).saveLearnedWindow("s1", 150000);

        session.setLearnedContextWindow(150000);
        assertEquals(170000, service.observeSuccessfulCall("s1", 160000, 10000));
        verify(sessionService).saveLearnedWindow("s1", 170000);
    }

    @Test
    void shrinkWindowPrefersReportedValue() {
        AgentXSessionEntity session = session();
        assertEquals(32000, service.shrinkWindow(session, 50000, 32000));
        assertEquals(32000, session.getLearnedContextWindow());
        verify(sessionService).saveLearnedWindow("s1", 32000);

        AgentXSessionEntity corrected = session();
        assertEquals(300000, service.shrinkWindow(corrected, 50000, 300000),
                "服务端报数高于当前学习值时以此纠正过度下调");
    }

    @Test
    void shrinkWindowFallsBackToEstimateRatio() {
        AgentXSessionEntity session = session();
        assertEquals(40000, service.shrinkWindow(session, 50000, 0));

        AgentXSessionEntity unknown = session();
        assertEquals(102400, service.shrinkWindow(unknown, 0, 0));
    }

    @Test
    void shrinkWindowClampsToLowerBound() {
        AgentXSessionEntity session = session();
        assertEquals(AgentXSessionService.MIN_LEARNED_WINDOW, service.shrinkWindow(session, 500, 0));
    }

    @Test
    void recoveryKeepMessagesStaysWithinFour() {
        assertEquals(2, service.recoveryKeepMessages());
        properties.getCompaction().setManualKeepMessages(6);
        assertEquals(4, service.recoveryKeepMessages());
    }

    @Test
    void invalidRatioFallsBackToDefault() {
        properties.getCompaction().setRatio(1.4);
        assertEquals(0.72, service.ratio());
        properties.getCompaction().setRatio(0);
        assertEquals(0.72, service.ratio());
        properties.getCompaction().setRatio(0.5);
        assertEquals(0.5, service.ratio());
    }

    @Test
    void summaryModelOverrideUsesConfiguredModel() {
        properties.getCompaction().setSummaryModel("summary-model");
        AgentXModelFactory factory = mock(AgentXModelFactory.class);
        when(factory.create(7L, "summary-model")).thenReturn(model);
        AgentXCompactionService overridden = new AgentXCompactionService(properties, factory,
                messageService, sessionService, publisher, new ObjectMapper(), quotaService, usageRecorder);

        overridden.compact(session(), "t1", null, messages(6), List.of(), 2, 1.0, "auto", 1).block();

        verify(factory).create(7L, "summary-model");
    }

    @Test
    void compactionSummaryUsageIsRecordedAsCompressWithoutReservation() {
        when(modelFactory.identity(7L, "gpt-test"))
                .thenReturn(new AgentXModelFactory.ModelIdentity(7L, "prov", "gpt-test"));
        LlmBillingContext.set(new LlmBillingSubject("u1", LlmUsageSource.CHAT, "s1", null, null));
        try {
            service.compact(session(), "t1", null, messages(6), List.of(), 2, 1.0, "auto", 1).block();
        } finally {
            LlmBillingContext.clear();
        }

        ArgumentCaptor<LlmBillingSubject> subject = ArgumentCaptor.forClass(LlmBillingSubject.class);
        verify(usageRecorder).recordEstimated(subject.capture(), eq(7L), eq("prov"), eq("gpt-test"),
                anyInt(), anyInt());
        assertEquals(LlmUsageSource.COMPRESS, subject.getValue().source());
        verify(quotaService, never()).tryReserve(any(), anyInt());
        verify(quotaService, never()).releaseReservation(any(), anyInt());
    }

    private AgentXSessionEntity session() {
        AgentXSessionEntity session = new AgentXSessionEntity();
        session.setSessionId("s1");
        session.setOwnerId("u1");
        session.setProviderId(7L);
        session.setModel("gpt-test");
        return session;
    }

    private List<Msg> messages(int count) {
        List<Msg> messages = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            messages.add(Msg.builder()
                    .role(i % 2 == 1 ? MsgRole.USER : MsgRole.ASSISTANT)
                    .textContent("消息 " + i)
                    .metadata(Map.of(AgentXCompactionService.METADATA_MESSAGE_ID, (long) i))
                    .build());
        }
        return messages;
    }

    private List<Msg> withSystem(List<Msg> conversation) {
        List<Msg> messages = new ArrayList<>();
        messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent("系统提示词").build());
        messages.addAll(conversation);
        return messages;
    }

    private static final class ScriptedModel extends ChatModelBase {

        private final String summary;
        private final AtomicInteger calls = new AtomicInteger();

        private ScriptedModel(String summary) {
            this.summary = summary;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            calls.incrementAndGet();
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(summary).build()))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "scripted-summary-model";
        }
    }
}
