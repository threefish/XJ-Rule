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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.agentx.stream.AgentXEventObserverRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.service.ChatFileAttachmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * AgentX 事件出口的两条承诺：聊天窗口只收结论，需要人答题时一定登记得上。
 * <p>
 * 「工具调用之前的开场白必须丢掉」是这里最值钱的一条：IM 消息发出去收不回来，
 * 「让我帮你查一下…」最后没下文，就是永久留在群里的垃圾。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class AgentXImEventSinkTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String OWNER = "zhangsan";
    private static final ConversationKey CONVERSATION =
            new ConversationKey(TriggerMode.WECOM_AIBOT.name(), ConversationKey.CHAT_TYPE_DM, OWNER);
    private static final String CONVERSATION_KEY = CONVERSATION.key();
    private static final String SESSION_ID = CONVERSATION.sessionId(CONNECTION_ID);
    private static final String TURN_ID = "turn-1";

    @Mock
    private ChannelReplyPort port;

    @Mock
    private ChannelConversationService conversationService;

    @Mock
    private ChatFileAttachmentService attachmentService;

    private AgentXEventObserverRegistry observerRegistry;
    private PendingInteractionRegistry interactionRegistry;
    private ChannelProperties properties;
    private AgentXImEventSink sink;
    private final AtomicInteger suspendedCount = new AtomicInteger();
    private final AtomicInteger finishCount = new AtomicInteger();

    /** 实际发出的帧：placeholder 为占位、finish 为收尾 */
    private final List<Frame> streamed = new ArrayList<>();
    private final List<String> pushed = new ArrayList<>();
    private final List<MediaFrame> media = new ArrayList<>();

    @BeforeEach
    void setUp() {
        observerRegistry = new AgentXEventObserverRegistry();
        interactionRegistry = new PendingInteractionRegistry(conversationService);
        properties = new ChannelProperties();
        sink = newSink(handle("req_1"), true);
        observerRegistry.register(SESSION_ID, sink);

        // 出口默认「发送成功」：否则 bubbleOpened 为假，所有内容都会改走推送，断言就测不到流式分支了
        lenient().when(port.replyStream(any(), any(), anyBoolean())).thenAnswer(invocation -> {
            streamed.add(new Frame(invocation.getArgument(1), invocation.getArgument(2)));
            return true;
        });
        lenient().when(port.push(any(), any(), any())).thenAnswer(invocation -> {
            pushed.add(invocation.getArgument(2));
            return true;
        });
        lenient().when(port.pushMedia(any(), any(), any(), anyLong(), any())).thenAnswer(invocation -> {
            media.add(new MediaFrame(invocation.getArgument(1), invocation.getArgument(2),
                    invocation.getArgument(3)));
            return true;
        });
    }

    @Test
    void runOpensWithPlaceholderAndFinishesOnTheAnswer() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID, "model", "m"));

        assertThat(streamed).hasSize(1);
        assertThat(streamed.get(0).text()).isEqualTo(properties.getPlaceholderText());
        assertThat(streamed.get(0).finish()).isFalse();

        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "今天共 128 单"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        assertThat(onlyFinishText()).isEqualTo("今天共 128 单");
        assertThat(finishCount.get()).isEqualTo(1);
        // 收尾后必须注销，否则会话里永远挂着一个没人认领的出口
        assertThat(observerRegistry.has(SESSION_ID)).isFalse();
    }

    @Test
    void openingRemarkIsDiscardedWhenTheModelGoesToAToolCall() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "让我帮你查一下今天的订单"));
        send(AgentXEventType.TOOL_CALL_START, Map.of("toolCallId", "c1", "name", "execute_ruleflow", "input", "{}"));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b2", "delta", "今天共 128 单"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        String sent = onlyFinishText();
        assertThat(sent).isEqualTo("今天共 128 单");
        assertThat(sent).doesNotContain("让我帮你查一下");
    }

    @Test
    void sourceTaggedEventsDoNotPolluteTheAnswer() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "答案"));
        // 子智能体/插话的正文不是本轮结论，打断也不是本轮自己的工具调用
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "s1", "delta", "子智能体过程", "source", "subagent"));
        send(AgentXEventType.TOOL_CALL_START, Map.of("toolCallId", "c1", "name", "x", "source", "subagent"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        assertThat(onlyFinishText()).isEqualTo("答案");
    }

    @Test
    void approvalRequiredOffersNumberedDecisionsAndRegistersTheTurn() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.APPROVAL_REQUIRED, Map.of("replyId", "ap_1", "kind", "tool",
                "toolCalls", List.of(Map.of("name", "execute_db_ddl",
                        "input", Map.of("sql", "alter table t add c int")))));

        String asked = lastStreamText();
        assertThat(asked).contains("需要你的确认").contains("execute_db_ddl")
                .contains("回复 1 允许执行").contains("回复 2 拒绝");
        PendingInteraction pending = interactionRegistry.find(CONVERSATION_KEY).orElseThrow();
        assertThat(pending.interactionId()).isEqualTo("ap_1");
        assertThat(pending.kind()).isEqualTo(PendingInteraction.Kind.APPROVAL);
        assertThat(pending.turnId()).isEqualTo(TURN_ID);
        assertThat(pending.sessionId()).isEqualTo(SESSION_ID);
        verify(conversationService).markPendingInteraction(eq(CONNECTION_ID), eq(CONVERSATION_KEY),
                eq("ap_1|APPROVAL"));
    }

    @Test
    void planExitBecomesPlanConfirmation() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.APPROVAL_REQUIRED, Map.of("replyId", "p_1", "kind", "plan_exit",
                "planFileName", "计划-1.md"));

        assertThat(lastStreamText()).contains("计划待确认").contains("计划-1.md")
                .contains("回复 1 按计划执行").contains("回复 3 暂存不执行");
        assertThat(interactionRegistry.find(CONVERSATION_KEY).orElseThrow().kind())
                .isEqualTo(PendingInteraction.Kind.PLAN_CONFIRM);
    }

    @Test
    void questionRendersNumberedOptionsAndRegistersTheConversation() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.QUESTION_ASKED, Map.of("replyId", "q_1", "kind", "question",
                "toolCalls", List.of(Map.of("name", "ask_user_question",
                        "input", Map.of("questions", List.of(Map.of(
                                "question", "要现在发布吗",
                                "options", List.of("立即发布", "明天再说"),
                                "multiSelect", false,
                                "allowFreeText", false)))))));

        String asked = lastStreamText();
        assertThat(asked).contains("需要你回答").contains("1. 立即发布").contains("2. 明天再说")
                .contains("请按编号回复");
        PendingInteraction pending = interactionRegistry.find(CONVERSATION_KEY).orElseThrow();
        assertThat(pending.kind()).isEqualTo(PendingInteraction.Kind.QUESTION);
        assertThat(pending.optionByNumber(2).label()).isEqualTo("明天再说");
        assertThat(pending.acceptsFreeText()).isFalse();
    }

    @Test
    void multipleQuestionsNumberContinuouslyAndForceNumberedAnswers() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.QUESTION_ASKED, Map.of("replyId", "q_1", "kind", "question",
                "toolCalls", List.of(Map.of("name", "ask_user_question",
                        "input", Map.of("questions", List.of(
                                Map.of("question", "要现在发布吗",
                                        "options", List.of("立即发布", "明天再说"),
                                        "multiSelect", false, "allowFreeText", false),
                                Map.of("question", "选哪个环境",
                                        "options", List.of("生产", "预发"),
                                        "multiSelect", true, "allowFreeText", true)))))));

        // 多问题时自由文本无法判定落在哪一题，只能要求按编号作答
        assertThat(lastStreamText()).contains("请按编号回复，多选可用逗号分隔");
        // 跨问题连续编号，避免「第2题的2」这种歧义
        PendingInteraction pending = interactionRegistry.find(CONVERSATION_KEY).orElseThrow();
        assertThat(pending.optionByNumber(3).label()).isEqualTo("生产");
        assertThat(pending.isMultiSelect(1)).isTrue();
        assertThat(pending.acceptsFreeText()).isFalse();
    }

    @Test
    void waitSuspensionExplainsItselfWithoutRegisteringAnInteraction() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.QUESTION_ASKED, Map.of("kind", "wait", "reason", "等待订单状态变化",
                "nextCheckAt", "10:30"));
        send(AgentXEventType.RUN_SUSPENDED, Map.of("turnId", TURN_ID));

        // wait_for 由后台作业续跑，不需要人答题
        assertThat(interactionRegistry.find(CONVERSATION_KEY)).isEmpty();
        assertThat(suspendedCount.get()).isEqualTo(1);
        assertThat(onlyFinishText()).contains("本轮已挂起").contains("等待订单状态变化").contains("持续检查");
    }

    @Test
    void answerAfterTheQuestionBubbleIsLockedGoesThroughProactivePush() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.APPROVAL_REQUIRED, Map.of("replyId", "ap_1", "kind", "tool",
                "toolCalls", List.of(Map.of("name", "execute_db_write"))));
        send(AgentXEventType.APPROVAL_RESULT, Map.of("replyId", "ap_1", "kind", "tool", "confirmed", true));
        // 恢复轮次会重新发 run_started；此时旧气泡已收尾锁定，不能再编辑
        doReturn(false).when(port).replyStream(any(), any(), anyBoolean());
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID, "resumed", true));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "已按你的选择执行"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 收尾后的气泡不可再编辑（协议限制），后续内容只能另发一条
        assertThat(pushed).containsExactly("已按你的选择执行");
        assertThat(streamed).hasSize(2);
        assertThat(interactionRegistry.find(CONVERSATION_KEY)).isEmpty();
    }

    @Test
    void lateApprovalResultDoesNotEraseTheNextQuestion() {
        send(AgentXEventType.APPROVAL_REQUIRED, Map.of("replyId", "ap_1", "kind", "tool",
                "toolCalls", List.of(Map.of("name", "send_message"))));
        send(AgentXEventType.QUESTION_ASKED, Map.of("replyId", "q_2", "kind", "question",
                "toolCalls", List.of(Map.of("name", "ask_user_question",
                        "input", Map.of("questions", List.of(Map.of(
                                "question", "选哪个环境",
                                "options", List.of("生产", "预发"),
                                "multiSelect", false, "allowFreeText", false)))))));

        // 结果事件按类型清理；无条件清理会抹掉刚登记的问题
        send(AgentXEventType.APPROVAL_RESULT, Map.of("replyId", "ap_1", "kind", "tool", "confirmed", true));

        assertThat(interactionRegistry.find(CONVERSATION_KEY).orElseThrow().interactionId()).isEqualTo("q_2");
    }

    @Test
    void runErrorIsToldToTheUserInsteadOfLeavingThePlaceholderAlone() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "已经查到的内容"));
        send(AgentXEventType.RUN_ERROR, Map.of("turnId", TURN_ID, "title", "模型调用失败",
                "message", "LLM 调用失败：配额用尽"));

        String sent = onlyFinishText();
        assertThat(sent).startsWith("已经查到的内容").contains("本轮没有完成").contains("配额用尽");
        assertThat(finishCount.get()).isEqualTo(1);
    }

    @Test
    void silentRoundIsStillAnsweredWithSomethingHonest() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 不能让用户永远停在占位文案上
        assertThat(onlyFinishText()).contains("本轮没有产生可回复的结论");
    }

    @Test
    void cancelledRoundOnlyRepliesWhenTextWasProduced() {
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "先说一半"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_CANCELLED));

        assertThat(onlyFinishText()).isEqualTo("先说一半");

        AgentXImEventSink quiet = newSink(handle("req_2"), false);
        quiet.onEvent(event(AgentXEventType.RUN_STARTED, Map.of("turnId", "turn-2")));
        quiet.onEvent(event(AgentXEventType.RUN_FINISHED, Map.of("turnId", "turn-2",
                "status", AgentXTurnEntity.STATUS_CANCELLED)));

        // 「停止」之后不再补一条无意义消息
        assertThat(streamed).hasSize(2);
        assertThat(pushed).isEmpty();
        assertThat(finishCount.get()).isEqualTo(2);
    }

    @Test
    void toolProducedFilesArePushedAfterTheAnswer() {
        send(AgentXEventType.TOOL_RESULT_END, Map.of("toolCallId", "c1", "result", Map.of("fileAttachments",
                List.of(artifact(11L, "报告.pdf", "application/pdf", 2048L),
                        artifact(11L, "报告.pdf", "application/pdf", 2048L)))));
        send(AgentXEventType.RUN_STARTED, Map.of("turnId", TURN_ID));
        send(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "报告已生成"));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 同一轮同一文件只发一次
        assertThat(media).containsExactly(new MediaFrame("报告.pdf", "application/pdf", 2048L));
        assertThat(onlyFinishText()).isEqualTo("报告已生成");
    }

    @Test
    void jsonStringResultsAreParsedForArtifactsToo() {
        String result = JsonUtils.obj2Json(Map.of("fileAttachments",
                List.of(artifact(21L, "导出.csv", "text/csv", 10L))));

        send(AgentXEventType.TOOL_RESULT_END, Map.of("toolCallId", "c1", "result", result));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 工具结果既可能是对象也可能是已序列化 JSON，两种都得认
        assertThat(media).containsExactly(new MediaFrame("导出.csv", "text/csv", 10L));
    }

    @Test
    void atMostFiveArtifactsPerRoundReachTheChat() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (long id = 1; id <= 7; id++) {
            items.add(artifact(id, "f" + id + ".txt", "text/plain", 1L));
        }

        send(AgentXEventType.TOOL_RESULT_END, Map.of("toolCallId", "c1",
                "result", Map.of("fileAttachments", items)));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 聊天窗口不是文件管理器：超出的产出仍留在会话文件里
        assertThat(media).hasSize(5);
    }

    @Test
    void urlsInOrdinaryToolResultsAreNotTreatedAsProducedFiles() {
        send(AgentXEventType.TOOL_RESULT_END, Map.of("toolCallId", "c1", "result",
                Map.of("url", "https://example.com/report.pdf", "title", "报告")));
        send(AgentXEventType.RUN_FINISHED, Map.of("turnId", TURN_ID, "status", AgentXTurnEntity.STATUS_DONE));

        // 搜索结果、引用链接不是本轮产出，自动下载会把一段回答变成一堆无关文件
        assertThat(media).isEmpty();
    }

    @Test
    void otherSessionsEventsAreIgnored() {
        AgentXEventRecord foreign = new AgentXEventRecord(null, "another-session", TURN_ID,
                AgentXEventType.RUN_STARTED, "{}", LocalDateTime.now());

        sink.onEvent(foreign);

        assertThat(streamed).isEmpty();
    }

    @Test
    void closingTheSinkReleasesItsPendingInteraction() {
        send(AgentXEventType.APPROVAL_REQUIRED, Map.of("replyId", "ap_1", "kind", "tool",
                "toolCalls", List.of(Map.of("name", "execute_db_ddl"))));
        assertThat(interactionRegistry.find(CONVERSATION_KEY)).isPresent();

        sink.onClosed();

        // 新出口接管旧出口：旧问题已经无处作答，别让下一条消息被它吞掉
        assertThat(interactionRegistry.find(CONVERSATION_KEY)).isEmpty();
    }

    @Test
    void roundWithoutACallbackHandleStillDeliversByPush() {
        AgentXImEventSink pushOnly = newSink(handle(null), false);
        pushOnly.onEvent(event(AgentXEventType.RUN_STARTED, Map.of("turnId", "turn-3")));
        pushOnly.onEvent(event(AgentXEventType.TEXT_DELTA, Map.of("blockId", "b1", "delta", "答案")));
        pushOnly.onEvent(event(AgentXEventType.RUN_FINISHED, Map.of("turnId", "turn-3",
                "status", AgentXTurnEntity.STATUS_DONE)));

        // 定时推送、重启后的续答都拿不到 req_id，此时答案必须走推送而不是无声消失
        assertThat(streamed).isEmpty();
        assertThat(pushed).containsExactly("答案");
    }

    @Test
    void questionAnsweredClearsOnlyTheQuestionRegistration() {
        send(AgentXEventType.QUESTION_ASKED, Map.of("replyId", "q_1", "kind", "question",
                "toolCalls", List.of(Map.of("name", "ask_user_question",
                        "input", Map.of("questions", List.of(Map.of(
                                "question", "要现在发布吗",
                                "options", List.of("立即发布"),
                                "multiSelect", false, "allowFreeText", false)))))));
        send(AgentXEventType.QUESTION_ANSWERED, Map.of("replyId", "q_1"));

        assertThat(interactionRegistry.find(CONVERSATION_KEY)).isEmpty();
        verify(conversationService, times(2)).markPendingInteraction(eq(CONNECTION_ID),
                eq(CONVERSATION_KEY), any());
    }

    private AgentXImEventSink newSink(ReplyHandle handle, boolean openBubble) {
        return new AgentXImEventSink(observerRegistry, interactionRegistry, port, handle,
                CONNECTION_ID, CONVERSATION_KEY, OWNER, SESSION_ID, properties, attachmentService,
                openBubble, suspendedCount::incrementAndGet, finishCount::incrementAndGet);
    }

    private ReplyHandle handle(String reqId) {
        return new ReplyHandle(CONNECTION_ID, TriggerMode.WECOM_AIBOT.name(), OWNER,
                ConversationKey.CHAT_TYPE_DM, reqId);
    }

    private void send(String type, Map<String, Object> payload) {
        sink.onEvent(event(type, payload));
    }

    private AgentXEventRecord event(String type, Map<String, Object> payload) {
        return new AgentXEventRecord(null, SESSION_ID, TURN_ID, type,
                JsonUtils.obj2Json(payload), LocalDateTime.now());
    }

    private Map<String, Object> artifact(long fileId, String fileName, String mimeType, long fileSize) {
        return Map.of("fileId", fileId, "fileName", fileName, "mimeType", mimeType, "fileSize", fileSize);
    }

    private String onlyFinishText() {
        List<String> finished = streamed.stream().filter(Frame::finish).map(Frame::text).toList();
        assertThat(finished).hasSize(1);
        return finished.get(0);
    }

    private String lastStreamText() {
        assertThat(streamed).isNotEmpty();
        return streamed.get(streamed.size() - 1).text();
    }

    /**
     * 一帧实际发往聊天的内容：占位帧 finish=false，收尾帧 finish=true
     */
    private record Frame(String text, boolean finish) {
    }

    private record MediaFrame(String fileName, String mimeType, long fileSize) {
    }
}
