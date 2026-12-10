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
package cn.xjbpm.rule.agentx;

import cn.xjbpm.rule.RuleEngineApplication;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.kernel.AgentXModelFactory;
import cn.xjbpm.rule.agentx.session.AgentXMessageService;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.session.AgentXTurnService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventStore;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.agentx.stream.AgentXRunRegistry;
import cn.xjbpm.rule.repository.AgentXMessageRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXTurnRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmUsageRecorder;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.extensions.model.openai.exception.OpenAIException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1 收口：真实 Spring 容器 + 假模型跑通「发送 → 运行 → 落库 → 快照/重放」。
 * <p>
 * 断线重连语义在这里按存储层验证：{@code replay(after)} 返回的 seq 严格递增，
 * 分段重放拼起来与全量一致（不丢不重）；快照返回的事件与 lastSeq 可供前端重建工具卡。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "rule.mcp.allow-anonymous=true",
        "service.config-refresh-initial-delay-ms=3600000",
        "service.llm.usage-flush-interval-ms=60000",
        "rule.agentx.model-retry-initial-backoff-ms=1",
        "rule.agentx.model-retry-max-backoff-ms=5"
})
class AgentXP1ChatFlowTest {

    private static final CapturingModel MODEL = new CapturingModel();

    /** 用假模型替换真实模型工厂：测试不输入凭据、不触达 LLM。 */
    @MockitoBean
    private AgentXModelFactory modelFactory;

    /** 保留真实发布逻辑，同时断言重试事件确实由运行链路发出。 */
    @MockitoSpyBean
    private AgentXEventPublisher eventPublisher;

    /** 保留真实记账逻辑，同时断言聊天模型调用确实进入用量账本。 */
    @MockitoSpyBean
    private LlmUsageRecorder usageRecorder;

    @Autowired
    private AgentXChatService chatService;
    @Autowired
    private AgentXSessionService sessionService;
    @Autowired
    private AgentXTurnService turnService;
    @Autowired
    private AgentXMessageService messageService;
    @Autowired
    private AgentXEventStore eventStore;
    @Autowired
    private AgentXRunRegistry runRegistry;
    @Autowired
    private AgentXSessionRepository sessionRepository;
    @Autowired
    private AgentXTurnRepository turnRepository;
    @Autowired
    private AgentXMessageRepository messageRepository;

    private final List<String> createdSessions = new ArrayList<>();

    @BeforeEach
    void setUp() {
        MODEL.reset();
        when(modelFactory.create(any(AgentXSessionEntity.class))).thenReturn(MODEL);
    }

    @AfterEach
    void cleanUp() {
        for (String sessionId : createdSessions) {
            try {
                messageService.all(sessionId).forEach(message -> messageRepository.deleteById(message.getId()));
                turnService.listBySession(sessionId)
                        .forEach(turn -> turnRepository.deleteById(turn.getTurnId()));
                eventStore.deleteBySession(sessionId);
                sessionRepository.deleteById(sessionId);
            } catch (Exception ignored) {
                // 清理失败不影响测试结论
            }
        }
        createdSessions.clear();
    }

    @Test
    void sendRunsPersistsAndReplaysWithoutGaps() throws Exception {
        AgentXChatVO.SendResult started = chatService.send("p1-user", null, "fake-model", null, "你好");
        String sessionId = started.getSessionId();
        String turnId = started.getTurnId();
        createdSessions.add(sessionId);

        AgentXTurnEntity turn = awaitTurn(turnId);
        assertEquals(AgentXTurnEntity.STATUS_DONE, turn.getStatus());
        assertEquals(12L, turn.getTokensIn());
        assertEquals(6L, turn.getTokensOut());

        ArgumentCaptor<LlmBillingSubject> billing = ArgumentCaptor.forClass(LlmBillingSubject.class);
        verify(usageRecorder).record(billing.capture(), any(), any(), any(), eq(12), eq(6), eq(18), eq(false));
        assertEquals("p1-user", billing.getValue().userId());
        assertEquals(LlmUsageSource.CHAT, billing.getValue().source());
        assertEquals(sessionId, billing.getValue().sessionId());

        // 会话状态在 turn.finish 之后才更新，RUN_FINISHED 又要等会话状态落库后才发出：
        // 先等终态事件，避免「轮次已 DONE、会话还没 IDLE」的收尾竞态。
        List<AgentXEventRecord> all = awaitEvent(sessionId, AgentXEventType.RUN_FINISHED);

        AgentXChatVO.Snapshot snapshot = chatService.snapshot("p1-user", sessionId);
        assertEquals(AgentXSessionEntity.STATUS_IDLE, snapshot.getSession().getStatus());

        List<AgentXChatVO.SnapshotMessage> messages = snapshot.getMessages();
        assertEquals(2, messages.size(), "应落库用户消息与助手消息");
        assertEquals("user", messages.get(0).getRole());
        assertEquals("你好", messages.get(0).getContent());
        AgentXChatVO.SnapshotMessage assistant = messages.get(1);
        assertEquals("assistant", assistant.getRole());
        assertTrue(String.valueOf(assistant.getContent()).contains(CapturingModel.REPLY));
        assertTrue(String.valueOf(assistant.getBlocks()).contains("text"));

        List<String> types = all.stream().map(AgentXEventRecord::type).toList();
        assertTrue(types.contains(AgentXEventType.RUN_STARTED), types.toString());
        assertTrue(types.contains(AgentXEventType.TEXT_CHECKPOINT), types.toString());
        assertTrue(types.contains(AgentXEventType.RUN_FINISHED), types.toString());
        for (int i = 1; i < all.size(); i++) {
            assertTrue(all.get(i).seq() > all.get(i - 1).seq(), "seq 必须严格递增: " + types);
        }

        // 断线重连：前半段 + after 游标的后半段 = 全量，且无重复 seq
        long mid = all.get(all.size() / 2).seq();
        List<AgentXEventRecord> head = all.stream().filter(event -> event.seq() <= mid).toList();
        List<AgentXEventRecord> tail = eventStore.replay(sessionId, mid, 500);
        Set<Long> seqs = new HashSet<>();
        head.forEach(event -> seqs.add(event.seq()));
        tail.forEach(event -> seqs.add(event.seq()));
        assertEquals(all.size(), seqs.size(), "分段重放不应丢事件或产生重复");
        assertTrue(tail.stream().anyMatch(event -> AgentXEventType.RUN_FINISHED.equals(event.type())));

        assertEquals(all.get(all.size() - 1).seq(), snapshot.getLastSeq());
    }

    @Test
    void secondSendWhileRunningIsRejected() {
        String owner = "p1-busy-user";
        AgentXSessionEntity session = sessionService.create(owner, "并发校验", "fake-model", null);
        createdSessions.add(session.getSessionId());
        AgentXRunRegistry.RunLease lease = runRegistry.acquire(
                session.getSessionId(), owner, "external-turn");
        try {
            AgentXException error = assertThrows(AgentXException.class, () -> chatService.send(
                    owner, session.getSessionId(), null, null, "再来一条"));
            assertEquals(AgentXException.CODE_BUSY, error.getCode());
            assertTrue(turnService.listBySession(session.getSessionId()).isEmpty(),
                    "被拒绝的消息不应建立轮次");
        } finally {
            lease.release();
        }
        assertFalse(runRegistry.isRunning(session.getSessionId()));
    }

    @Test
    void snapshotOfForeignSessionIsNotFound() {
        AgentXSessionEntity session = sessionService.create("owner-a", "归属校验", "fake-model", null);
        createdSessions.add(session.getSessionId());

        AgentXException error = assertThrows(AgentXException.class,
                () -> chatService.snapshot("owner-b", session.getSessionId()));
        assertEquals(AgentXException.CODE_NOT_FOUND, error.getCode());
    }

    @Test
    void stopWithoutRunningTurnIsRejected() {
        AgentXSessionEntity session = sessionService.create("owner-c", "停止校验", "fake-model", null);
        createdSessions.add(session.getSessionId());

        AgentXException error = assertThrows(AgentXException.class,
                () -> chatService.stop("owner-c", session.getSessionId()));
        assertEquals(AgentXException.CODE_INVALID_STATE, error.getCode());
    }

    @Test
    void modelAuthFailureYieldsFriendlyRunErrorEvent() throws Exception {
        when(modelFactory.create(any(AgentXSessionEntity.class))).thenReturn(new FailingModel(
                OpenAIException.create(401,
                        "HTTP transport error during streaming: HTTP request failed with status 401"
                                + " | {\"detail\":\"无效的令牌格式，需要 sk- 前缀\"}",
                        null, "{\"detail\":\"无效的令牌格式，需要 sk- 前缀\"}")));

        AgentXChatVO.SendResult started = chatService.send("p1-error-user", null, "fake-model", null, "你好");
        String sessionId = started.getSessionId();
        String turnId = started.getTurnId();
        createdSessions.add(sessionId);

        AgentXTurnEntity turn = awaitTurn(turnId);
        assertEquals(AgentXTurnEntity.STATUS_ERROR, turn.getStatus());
        assertEquals("MODEL_AUTH_FAILED", turn.getErrorCode());
        assertTrue(turn.getErrorMessage().contains("模型管理"), turn.getErrorMessage());

        AgentXEventRecord errorEvent = awaitEvent(sessionId, AgentXEventType.RUN_ERROR).stream()
                .filter(event -> AgentXEventType.RUN_ERROR.equals(event.type()))
                .findFirst().orElseThrow();
        Map<?, ?> payload = new ObjectMapper().readValue(errorEvent.payloadJson(), Map.class);
        assertEquals("MODEL_AUTH_FAILED", payload.get("code"));
        assertEquals("模型服务鉴权失败", payload.get("title"));
        assertTrue(String.valueOf(payload.get("message")).contains("无效的令牌格式"), payload.toString());
        assertTrue(String.valueOf(payload.get("detail")).contains("status 401"), payload.toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void serverErrorIsRetriedThenTurnCompletes() throws Exception {
        FlakyModel flaky = new FlakyModel(2, OpenAIException.create(
                500, "HTTP transport error during streaming: status 500", null, "{}"));
        when(modelFactory.create(any(AgentXSessionEntity.class))).thenReturn(flaky);

        AgentXChatVO.SendResult started = chatService.send("p1-retry-user", null, "fake-model", null, "你好");
        String sessionId = started.getSessionId();
        String turnId = started.getTurnId();
        createdSessions.add(sessionId);

        AgentXTurnEntity turn = awaitTurn(turnId);
        assertEquals(AgentXTurnEntity.STATUS_DONE, turn.getStatus(), turn.getErrorMessage());
        assertEquals(3, flaky.calls(), "两次 5xx 后第三次应成功");
        assertTrue(turn.getErrorMessage() == null);

        ArgumentCaptor<Map<String, Object>> payloads = ArgumentCaptor.forClass(Map.class);
        verify(eventPublisher, times(2))
                .emit(eq(sessionId), eq(turnId), eq(AgentXEventType.RETRY), payloads.capture());
        List<Map<String, Object>> retries = payloads.getAllValues();
        assertEquals(1, retries.get(0).get("attempt"));
        assertEquals(2, retries.get(0).get("max"));
        assertTrue(String.valueOf(retries.get(0).get("message")).contains("HTTP 500"), retries.get(0).toString());
        assertEquals(2, retries.get(1).get("attempt"));

        List<AgentXChatVO.SnapshotMessage> messages =
                chatService.snapshot("p1-retry-user", sessionId).getMessages();
        assertTrue(String.valueOf(messages.get(1).getContent()).contains(CapturingModel.REPLY));
    }

    /** 终态事件在轮次结束标记之后才落库：等到事件可重放再断言，避免测试竞态。 */
    private List<AgentXEventRecord> awaitEvent(String sessionId, String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<AgentXEventRecord> events = eventStore.replay(sessionId, 0L, 500);
            if (events.stream().anyMatch(event -> type.equals(event.type()))) {
                return events;
            }
            Thread.sleep(20);
        }
        return eventStore.replay(sessionId, 0L, 500);
    }

    private AgentXTurnEntity awaitTurn(String turnId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            AgentXTurnEntity turn = turnService.require(turnId);
            if (!AgentXTurnEntity.STATUS_RUNNING.equals(turn.getStatus())) {
                return turn;
            }
            Thread.sleep(50);
        }
        fail("轮次未在超时内结束: " + turnService.require(turnId).getStatus());
        return null;
    }

    /** 固定文本回复的假模型：不触达真实 LLM，但会记录收到的消息便于排查。 */
    static final class CapturingModel extends ChatModelBase {
        static final String REPLY = "你好，我是智能助手。";

        private final List<List<Msg>> received = new CopyOnWriteArrayList<>();

        void reset() {
            received.clear();
        }

        List<List<Msg>> received() {
            return received;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            received.add(List.copyOf(messages));
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(REPLY).build()))
                    .usage(new ChatUsage(12, 6, 0.01))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "fake-model";
        }
    }

    /** 前 N 次返回指定错误，之后正常回复：用于验证模型层重试真正发生。 */
    static final class FlakyModel extends ChatModelBase {

        private final int failures;
        private final RuntimeException error;
        private final AtomicInteger calls = new AtomicInteger();

        FlakyModel(int failures, RuntimeException error) {
            this.failures = failures;
            this.error = error;
        }

        int calls() {
            return calls.get();
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            if (calls.getAndIncrement() < failures) {
                return Flux.error(error);
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(CapturingModel.REPLY).build()))
                    .usage(new ChatUsage(12, 6, 0.01))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "fake-model";
        }
    }

    /** 模型调用直接失败的假模型：用于验证 run_error 的用户化负载。 */
    static final class FailingModel extends ChatModelBase {

        private final RuntimeException error;

        FailingModel(RuntimeException error) {
            this.error = error;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            return Flux.error(error);
        }

        @Override
        public String getModelName() {
            return "fake-model";
        }
    }
}
