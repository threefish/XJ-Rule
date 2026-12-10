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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 微信里的文字答复 → AgentX 挂起轮次的交互结果。
 * <p>
 * IM 没有按钮，「回复 1」必须精确等价于前端点第一个选项；解释不了的文本也要被消费掉，
 * 否则它会被当成新问题交给模型，问题和答案就错开了。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ChannelInteractionResolverTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String KEY = "WECOM_AIBOT:dm:zhangsan";
    private static final String SESSION_ID = "6c1d4cbe-2f86-3a4c-8f4f-4f3f8f5f0a11";
    private static final String TURN_ID = "turn-1";
    private static final String OWNER = "zhangsan";

    @Mock
    private AgentXChatService chatService;

    @Mock
    private PendingInteractionRegistry registry;

    private ChannelInteractionResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new ChannelInteractionResolver(chatService, registry);
    }

    @Test
    void approvalReplyOneAllowsAndUsesTheDefaultNote() {
        String reply = resolver.resolve(approval("ap_1"), "1");

        assertThat(reply).contains("已收到你的选择").contains("允许执行");
        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, true, "微信侧确认执行");
        verify(registry).clear(KEY, PendingInteraction.Kind.APPROVAL);
    }

    @Test
    void approvalReplyTwoCarriesTheReasonTheUserWrote() {
        resolver.resolve(approval("ap_1"), "2 生产环境今天封网");

        // 拒绝原因回灌给模型，比孤零零一句「用户拒绝」有用得多
        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, false, "生产环境今天封网");
    }

    @Test
    void approvalAcceptsTheDecisionLabelWithoutANumber() {
        String reply = resolver.resolve(approval("ap_1"), "允许执行");

        assertThat(reply).contains("已收到你的选择").contains("允许执行");
        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, true, "微信侧确认执行");
        verify(registry).clear(KEY, PendingInteraction.Kind.APPROVAL);
    }

    @Test
    void approvalLabelDeclineIsAlsoAccepted() {
        resolver.resolve(approval("ap_1"), "拒绝");

        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, false, "微信侧拒绝");
    }

    @Test
    void outOfRangeDecisionIsRefusedWithTheNumberedHint() {
        String reply = resolver.resolve(approval("ap_1"), "3");

        assertThat(reply).contains("请回复编号").contains("1=允许执行").contains("2=拒绝");
        verifyNoInteractions(chatService);
    }

    @Test
    void multipleNumbersForASingleDecisionAreRefused() {
        String reply = resolver.resolve(approval("ap_1"), "1 2");

        assertThat(reply).contains("请回复编号");
        verifyNoInteractions(chatService);
    }

    @Test
    void planConfirmationReplyTwoMeansAdjust() {
        resolver.resolve(decision(PendingInteraction.Kind.PLAN_CONFIRM, "pc_1"), "2");

        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, false, "需要调整");
    }

    @Test
    void planConfirmationReplyOneApprovesThePlan() {
        resolver.resolve(decision(PendingInteraction.Kind.PLAN_CONFIRM, "pc_1"), "1");

        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, true, null);
    }

    @Test
    void planConfirmationReplyThreeShelvesThePlan() {
        resolver.resolve(decision(PendingInteraction.Kind.PLAN_CONFIRM, "pc_1"), "3");

        // 与网页端 shelve 的语义保持一致：计划文件保留，暂不执行
        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, false, "暂存计划，请暂停执行");
    }

    @Test
    void modelSwitchReplyTwoStopsThisTurn() {
        String reply = resolver.resolve(decision(PendingInteraction.Kind.MODEL_SWITCH, "ms_1"), "2");

        verify(chatService).stopBySession(SESSION_ID);
        assertThat(reply).contains("停止本轮");
    }

    @Test
    void modelSwitchReplyOneKeepsWaiting() {
        String reply = resolver.resolve(decision(PendingInteraction.Kind.MODEL_SWITCH, "ms_1"), "1");

        assertThat(reply).contains("继续等待");
        verify(chatService, never()).stopBySession(anyString());
        verify(registry).clear(KEY, PendingInteraction.Kind.MODEL_SWITCH);
    }

    @Test
    void questionReplyByNumberSendsTheExactOptionLabel() {
        String reply = resolver.resolve(question("q_1", "1 是继续", "2 是放弃"), "2");

        // 选项原文必须逐字一致，改写了模型认不出自己给的候选项
        List<AgentXChatService.QuestionAnswer> answers = captureAnswers();
        assertThat(answers).singleElement().satisfies(answer -> {
            assertThat(answer.questionIndex()).isZero();
            assertThat(answer.selected()).containsExactly("放弃");
        });
        assertThat(reply).isNull();
    }

    @Test
    void multiSelectQuestionAcceptsCommaSeparatedNumbers() {
        resolver.resolve(multiSelectQuestion("q_2", "1 是A", "2 是B", "3 是C"), "1,3");

        assertThat(captureAnswers().get(0).selected()).containsExactly("A", "C");
    }

    @Test
    void singleSelectQuestionRefusesTwoNumbers() {
        String reply = resolver.resolve(question("q_multi_on_single", "1 是继续", "2 是放弃"), "1,2");

        assertThat(reply).contains("只能选一项");
        verifyNoInteractions(chatService);
    }

    @Test
    void unknownOptionNumberIsReportedInsteadOfGuessing() {
        String reply = resolver.resolve(question("q_unknown", "1 是继续", "2 是放弃"), "5");

        assertThat(reply).contains("没有编号 5 这一项");
        verifyNoInteractions(chatService);
    }

    @Test
    void freeTextIsAllowedOnlyWhenTheQuestionOffersIt() {
        String reply = resolver.resolve(freeTextQuestion("q_3", "1 是继续", "2 是放弃"), "先按 A 方案走，稍后再定");

        assertThat(reply).isNull();
        verify(chatService).answer(OWNER, SESSION_ID, TURN_ID, "先按 A 方案走，稍后再定");
    }

    @Test
    void freeTextIsRefusedWhenTheQuestionHasNoCustomInput() {
        String reply = resolver.resolve(question("q_no_custom", "1 是继续", "2 是放弃"), "随便你");

        assertThat(reply).contains("请按编号回复");
        verifyNoInteractions(chatService);
    }

    @Test
    void extraTextAfterTheNumberIsKeptAsASupplement() {
        resolver.resolve(freeTextQuestion("q_3", "1 是继续", "2 是放弃"), "1 但要先通知运维");

        List<AgentXChatService.QuestionAnswer> answers = captureAnswers();
        assertThat(answers).anySatisfy(answer -> {
            assertThat(answer.questionIndex()).isZero();
            assertThat(answer.selected()).containsExactly("继续");
        });
        assertThat(answers).anySatisfy(answer -> {
            assertThat(answer.selected()).isEmpty();
            assertThat(answer.customText()).isEqualTo("但要先通知运维");
        });
    }

    @Test
    void nonTextMessageKeepsTheQuestionPending() {
        String reply = resolver.resolve(approval("ap_1"), null);

        // 图片/文件不能充当答复：说清楚等什么，别让人以为已经回答了
        assertThat(reply).contains("请回复编号");
        verifyNoInteractions(chatService);
    }

    @Test
    void answeredWaiterThatAlreadyGoneIsReportedHonestly() {
        when(chatService.approve(eq(OWNER), eq(SESSION_ID), eq(TURN_ID), anyBoolean(), anyString()))
                .thenThrow(new AgentXException(AgentXException.CODE_INVALID_STATE, "没有待确认的操作"));

        String reply = resolver.resolve(approval("ap_1"), "1");

        // 轮次已不在挂起态（超时/被停止/进程重启），绝不能假装答复成功
        assertThat(reply).contains("上一个问题已经结束");
        verify(registry).clear(KEY, PendingInteraction.Kind.APPROVAL);
    }

    @Test
    void stopRejectsAPendingApprovalSoTheSuspendedTurnCanConclude() {
        resolver.stop(approval("ap_1"));

        verify(chatService).approve(OWNER, SESSION_ID, TURN_ID, false,
                "用户要求停止本轮，请直接结束并给出简短结论。");
        verify(registry).clear(KEY, PendingInteraction.Kind.APPROVAL);
    }

    @Test
    void stopAnswersAPendingQuestionWithTheStopInstruction() {
        resolver.stop(question("q_1", "1 是继续", "2 是放弃"));

        verify(chatService).answer(OWNER, SESSION_ID, TURN_ID,
                "用户要求停止本轮，请直接结束并给出简短结论。");
        verify(registry).clear(KEY, PendingInteraction.Kind.QUESTION);
    }

    @Test
    void stopIsQuietWhenTheTurnIsAlreadyGone() {
        doThrow(new AgentXException(AgentXException.CODE_INVALID_STATE, "没有待确认的操作"))
                .when(chatService).approve(eq(OWNER), eq(SESSION_ID), eq(TURN_ID), anyBoolean(), anyString());

        resolver.stop(approval("ap_1"));

        verify(registry).clear(KEY, PendingInteraction.Kind.APPROVAL);
    }

    private List<AgentXChatService.QuestionAnswer> captureAnswers() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AgentXChatService.QuestionAnswer>> captor = ArgumentCaptor.forClass(List.class);
        verify(chatService).answer(eq(OWNER), eq(SESSION_ID), eq(TURN_ID), isNull(), captor.capture());
        return captor.getValue();
    }

    private PendingInteraction approval(String id) {
        return PendingInteraction.ofDecision(PendingInteraction.Kind.APPROVAL, id, CONNECTION_ID, KEY,
                OWNER, SESSION_ID, TURN_ID);
    }

    private PendingInteraction decision(PendingInteraction.Kind kind, String id) {
        return PendingInteraction.ofDecision(kind, id, CONNECTION_ID, KEY, OWNER, SESSION_ID, TURN_ID);
    }

    private PendingInteraction question(String id, String... labels) {
        return buildQuestion(id, labels, false, false);
    }

    private PendingInteraction multiSelectQuestion(String id, String... labels) {
        return buildQuestion(id, labels, true, false);
    }

    private PendingInteraction freeTextQuestion(String id, String... labels) {
        return buildQuestion(id, labels, false, true);
    }

    /**
     * labels 形如「1 是继续」：编号与选项原文都来自发出去的那份文案，两处必须一致
     */
    private PendingInteraction buildQuestion(String id, String[] labels, boolean multiSelect,
                                             boolean allowCustomInput) {
        List<PendingInteraction.OptionRef> options = new ArrayList<>();
        int number = 1;
        for (String raw : labels) {
            String[] parts = raw.split(" ", 2);
            options.add(new PendingInteraction.OptionRef(number++, 0, parts[1].replace("是", "")));
        }
        return new PendingInteraction(id, PendingInteraction.Kind.QUESTION, CONNECTION_ID, KEY,
                OWNER, SESSION_ID, TURN_ID, System.currentTimeMillis(), options,
                List.of(new PendingInteraction.QuestionShape(0, multiSelect, allowCustomInput)));
    }
}
