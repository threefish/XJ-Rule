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

import cn.xjbpm.rule.dispatcher.AgentDispatchWorker;
import cn.xjbpm.rule.dispatcher.MessageDispatcher;
import cn.xjbpm.rule.dispatcher.RouteSubscriber;
import cn.xjbpm.rule.node.enums.RouteTargetKind;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.repository.entity.ChannelIdentityEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 入站消息过门的顺序：去重 → 控制指令 → 待答交互 → 路由 → 会话互斥。
 * <p>
 * 顺序本身就是行为契约。待答交互排在路由之前，用户回答「1」才不会被当成一个新话题；
 * 控制指令排在待答交互之前，正被问题卡住时打「停止」才不会被解析成「请回复编号」。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@ExtendWith(MockitoExtension.class)
class ChannelInboundRouterTest {

    private static final Long CONNECTION_ID = 9L;
    private static final String CHANNEL = TriggerMode.WECOM_AIBOT.name();
    private static final String DM_KEY = CHANNEL + ":dm:zhangsan";
    private static final String GROUP_KEY = CHANNEL + ":group:wrchat_group";

    @Mock
    private ChannelMessageLogService messageLogService;
    @Mock
    private ChannelIdentityService identityService;
    @Mock
    private ChannelConversationService conversationService;
    @Mock
    private PendingInteractionRegistry interactionRegistry;
    @Mock
    private ChannelInteractionResolver interactionResolver;
    @Mock
    private ConversationTurnGuard turnGuard;
    @Mock
    private ChannelReplyRegistry replyRegistry;
    @Mock
    private ChannelReplyPort port;
    @Mock
    private MessageDispatcher messageDispatcher;
    @Mock
    private AgentDispatchWorker agentDispatchWorker;

    private ChannelProperties properties;
    private ChannelInboundRouter router;

    /**
     * 每个用例只改动这些状态，桩本身保持一份，避免同一方法在多个用例里重复打桩
     */
    private String boundOwner;
    private boolean firstDelivery = true;
    private boolean acquireSucceeds = true;
    private boolean conversationBusy;
    private boolean runBusy;
    private PendingInteraction pending;
    private final List<RouteSubscriber> matched = new ArrayList<>();
    private final List<String> replies = new ArrayList<>();

    @BeforeEach
    void setUp() {
        properties = new ChannelProperties();
        router = new ChannelInboundRouter(messageLogService, identityService, conversationService,
                interactionRegistry, interactionResolver, turnGuard, replyRegistry, properties,
                messageDispatcher, agentDispatchWorker);

        lenient().when(messageLogService.recordInbound(any(), any())).thenAnswer(invocation -> firstDelivery);
        lenient().when(identityService.resolve(any(), any())).thenAnswer(invocation -> boundOwner == null
                ? Optional.empty() : Optional.of(identity(boundOwner)));
        lenient().when(replyRegistry.find(any())).thenReturn(port);
        lenient().when(port.replyText(any(), any(), any())).thenAnswer(invocation -> {
            replies.add(invocation.getArgument(2));
            return true;
        });
        lenient().when(interactionRegistry.find(any())).thenAnswer(invocation -> Optional.ofNullable(pending));
        lenient().when(messageDispatcher.matchRoutes(any(), any())).thenReturn(matched);
        lenient().when(messageDispatcher.flowKeysOf(any())).thenAnswer(invocation -> flowKeysOf(matched));
        lenient().when(turnGuard.tryAcquire(any(), anyLong())).thenAnswer(invocation -> acquireSucceeds);
        lenient().when(turnGuard.isRunning(any())).thenAnswer(invocation -> conversationBusy);
        lenient().when(agentDispatchWorker.isBusy(any())).thenAnswer(invocation -> runBusy);
    }

    @Test
    void duplicateDeliveryRepliesNothing() {
        firstDelivery = false;
        agentRoute(null);

        router.route(dm("今天订单多少", "msg_dup"));

        // 重连补投同一条消息时，去重必须排在任何回复动作之前
        assertThat(replies).isEmpty();
        verify(messageDispatcher, never()).matchRoutes(any(), any());
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void inboundLogKeepsTheBoundOwnerOfTheSender() {
        boundOwner = "u_bob";
        flowRoute();

        router.route(dm("查订单", "msg_1"));

        verify(messageLogService).recordInbound(any(), eq("u_bob"));
    }

    @Test
    void stopCommandCancelsTheRoundAndIsNotReadAsAnAnswer() {
        conversationBusy = true;
        pending = question("q_1");

        router.route(dm("停止", "msg_2"));

        // 正卡在提问上时，「停止」不能被解析成「请回复编号」；答复由挂起轮次回填为停止指令
        verify(interactionResolver).stop(pending);
        verify(agentDispatchWorker, never()).stopSession(any());
        verify(interactionResolver, never()).resolve(any(), any());
        assertThat(replies).containsExactly("已停止本轮。");
    }

    @Test
    void stopWordInAnIdleConversationIsJustAnOrdinaryMessage() {
        boundOwner = "u_bob";
        agentRoute(null);

        router.route(dm("取消", "msg_3"));

        // 空闲群里一句普通的「取消」不该被吃掉，照常走路由
        verify(agentDispatchWorker, never()).stopSession(any());
        assertThat(replies).isEmpty();
        verify(agentDispatchWorker).start(any(), any(), any(), any());
    }

    @Test
    void aPendingAnswerIsConsumedBeforeRoutesAreMatched() {
        pending = question("q_1");
        when(interactionResolver.resolve(pending, "1")).thenReturn("已按你的选择继续");
        agentRoute(null);

        router.route(dm("1", "msg_4"));

        assertThat(replies).containsExactly("已按你的选择继续");
        verify(messageDispatcher, never()).matchRoutes(any(), any());
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void anOrphanMarkerSaysTheQuestionWentAway() {
        when(interactionRegistry.hasOrphanMarker(CONNECTION_ID, DM_KEY)).thenReturn(true);
        agentRoute(null);

        router.route(dm("1", "msg_5"));

        // 内存没有登记说明等待方随重启消失了，绝不能假装收到了答案
        verify(interactionRegistry).consumeOrphanMarker(CONNECTION_ID, DM_KEY);
        assertThat(replies.get(0)).contains("已经失效").contains("重新发起");
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void unboundSenderGetsAPairingCodeAndNoRound() {
        agentRoute(null);
        when(identityService.issuePairingCode(CONNECTION_ID, CHANNEL, "zhangsan", "张三")).thenReturn("7F3K9Q");

        router.route(dm("帮我查订单", "msg_6"));

        // 严格绑定：未绑定者只拿到配对码，一轮都不开
        assertThat(replies.get(0)).contains("7F3K9Q").contains("聊天账号绑定");
        verifyNoInteractions(agentDispatchWorker);
        verify(conversationService, never()).upsert(any(), any(), any());
    }

    @Test
    void groupRouteWithoutAnOwnerRefusesToRun() {
        boundOwner = "u_bob";
        agentRoute(null);

        router.route(group("今天订单多少", "msg_7"));

        // 群会话归路由上指定的责任人，缺失时必须说明怎么补，而不是借某个成员的账号跑
        assertThat(replies.get(0)).contains("责任人");
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void groupRoundRunsAsTheRouteOwnerNotTheSpeaker() {
        boundOwner = "u_bob";
        agentRoute("{\"ownerId\":\"u_owner\"}");

        router.route(group("今天订单多少", "msg_8"));

        ChannelTurnContext context = startedContext();
        assertThat(context.ownerId()).isEqualTo("u_owner");
        assertThat(context.sender().channelUserId()).isEqualTo("lisi");
        assertThat(context.sessionId()).isEqualTo(sessionId(GROUP_KEY));
    }

    @Test
    void flowTargetRunsIndependentlyOfIdentity() {
        matched.add(flowRouteOf());

        router.route(dm("触发流程", "msg_9"));

        // 规则流目标不读个人数据，未绑定也照常执行；异步执行没有回程，至少回一句已受理
        verify(messageDispatcher).executeFlows(eq(CONNECTION_ID), any(), eq(Set.of("flow_a")));
        assertThat(replies).containsExactly("已收到，规则流已开始执行。执行结果可在 Web 端查看执行记录。");
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void bothTargetsOfTheSameRouteRunTogether() {
        boundOwner = "u_bob";
        matched.add(flowRouteOf());
        matched.add(agentRouteOf(null));

        router.route(dm("混合目标", "msg_10"));

        verify(messageDispatcher).executeFlows(eq(CONNECTION_ID), any(), eq(Set.of("flow_a")));
        verify(agentDispatchWorker).start(any(), any(), any(), any());
        // 有智能助手接管回答时不再发「已受理」，避免同一句话出现两条回复
        assertThat(replies).isEmpty();
    }

    @Test
    void aFlowOnlyMessageWithoutAReplyHandleStillRuns() {
        matched.add(flowRouteOf());
        InboundMessage noHandle = new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT,
                new ConversationKey(CHANNEL, ConversationKey.CHAT_TYPE_DM, "zhangsan"),
                new ChannelSender("zhangsan", "张三"), null, "触发流程", "text", List.of(),
                "msg_16", payload("触发流程"), LocalDateTime.now());

        router.route(noHandle);

        // 回调句柄缺失只影响怎么回执，不影响流程本身执行
        verify(messageDispatcher).executeFlows(eq(CONNECTION_ID), any(), eq(Set.of("flow_a")));
    }

    @Test
    void busyConversationIsToldToWait() {
        boundOwner = "u_bob";
        acquireSucceeds = false;
        agentRoute(null);

        router.route(dm("再问一次", "msg_11"));

        assertThat(replies.get(0)).contains("上一条还在处理中");
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void nonTextMessageDegradesToAHintInsteadOfSilence() {
        boundOwner = "u_bob";
        agentRoute(null);
        InboundMessage voice = new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT,
                new ConversationKey(CHANNEL, ConversationKey.CHAT_TYPE_DM, "zhangsan"),
                new ChannelSender("zhangsan", "张三"), new ReplyHandle(CONNECTION_ID, CHANNEL, "zhangsan",
                ConversationKey.CHAT_TYPE_DM, "req_1"), null, "voice", List.of(), "msg_12", "{}",
                LocalDateTime.now());

        router.route(voice);

        assertThat(replies.get(0)).contains("暂时只支持文字、图片和文件提问").contains("语音");
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void imageOnlyTurnReachesTheAgentWithItsMedia() {
        boundOwner = "u_bob";
        agentRoute(null);
        InboundMessage image = new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT,
                new ConversationKey(CHANNEL, ConversationKey.CHAT_TYPE_DM, "zhangsan"),
                new ChannelSender("zhangsan", "张三"), new ReplyHandle(CONNECTION_ID, CHANNEL, "zhangsan",
                ConversationKey.CHAT_TYPE_DM, "req_1"), null, "image",
                List.of(new InboundMedia("image", "https://down.example/x", "k1")),
                "msg_img", "{\"msgtype\":\"image\"}", LocalDateTime.now());

        router.route(image);

        // 没有文字不等于没有内容：图片/文件照样开轮，降级文案只留给真正读不到的类型
        ChannelTurnContext context = startedContext();
        assertThat(context.text()).isNull();
        assertThat(context.media()).extracting(InboundMedia::url).containsExactly("https://down.example/x");
        assertThat(replies).isEmpty();
    }

    @Test
    void echoModeConfirmsReceiptWithoutRunningAnything() {
        properties.setEchoMode(true);
        boundOwner = "u_bob";
        agentRoute(null);

        router.route(dm("连通性测试", "msg_13"));

        // 让传输与认知各自起落：只回执，不跑流程也不跑助手
        assertThat(replies).containsExactly("收到: 连通性测试");
        verify(messageDispatcher, never()).matchRoutes(any(), any());
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void agentTargetWithoutAReplyPortIsSkipped() {
        when(replyRegistry.find(any())).thenReturn(null);
        boundOwner = "u_bob";
        matched.add(flowRouteOf());
        matched.add(agentRouteOf(null));

        router.route(dm("混合目标", "msg_14"));

        // 没有出口时规则流照常跑，智能助手这一目标只能跳过——它必须能把答案发回去
        verify(messageDispatcher).executeFlows(eq(CONNECTION_ID), any(), eq(Set.of("flow_a")));
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void messageWithoutAConversationKeepsTheLegacyDispatch() {
        InboundMessage mqLike = new InboundMessage(CONNECTION_ID, TriggerMode.KAFKA, null, null, null,
                null, "text", List.of(), null, "{\"orderId\":\"A1\"}", LocalDateTime.now());

        router.route(mqLike);

        verify(messageDispatcher).dispatch(CONNECTION_ID, "{\"orderId\":\"A1\"}");
        verify(messageLogService, never()).recordInbound(any(), any());
        verifyNoInteractions(agentDispatchWorker);
    }

    @Test
    void handlingFailureIsToldToTheUserInsteadOfGoingSilent() {
        agentRoute(null);
        when(messageDispatcher.matchRoutes(any(), any())).thenThrow(new IllegalStateException("规则解析失败"));

        router.route(dm("查订单", "msg_15"));

        assertThat(replies.get(0)).contains("处理时出错了");
    }

    private ChannelTurnContext startedContext() {
        ArgumentCaptor<ChannelTurnContext> captor = ArgumentCaptor.forClass(ChannelTurnContext.class);
        verify(agentDispatchWorker).start(captor.capture(), any(), any(), any());
        return captor.getValue();
    }

    private void agentRoute(String agentConfig) {
        matched.add(agentRouteOf(agentConfig));
    }

    private void flowRoute() {
        matched.add(flowRouteOf());
    }

    private RouteSubscriber agentRouteOf(String agentConfig) {
        RouteSubscriber route = new RouteSubscriber();
        route.setRouteId(70L);
        route.setTargetKind(RouteTargetKind.AGENT);
        route.setAgentModel("gpt-4o");
        route.setAgentConfig(agentConfig);
        return route;
    }

    private RouteSubscriber flowRouteOf() {
        RouteSubscriber route = new RouteSubscriber();
        route.setRouteId(71L);
        route.setTargetKind(RouteTargetKind.FLOW);
        route.setFlowKeys(new LinkedHashSet<>(List.of("flow_a")));
        return route;
    }

    private Set<String> flowKeysOf(List<RouteSubscriber> routes) {
        Set<String> keys = new LinkedHashSet<>();
        for (RouteSubscriber route : routes) {
            if (!route.isAgentTarget() && route.getFlowKeys() != null) {
                keys.addAll(route.getFlowKeys());
            }
        }
        return keys;
    }

    private PendingInteraction question(String interactionId) {
        return new PendingInteraction(interactionId, PendingInteraction.Kind.QUESTION, CONNECTION_ID, DM_KEY,
                "u_bob", sessionId(DM_KEY), "turn-1", System.currentTimeMillis(), List.of(), List.of());
    }

    private ChannelIdentityEntity identity(String ownerId) {
        ChannelIdentityEntity entity = new ChannelIdentityEntity();
        entity.setOwnerId(ownerId);
        return entity;
    }

    private String sessionId(String conversationKey) {
        String[] parts = conversationKey.split(":");
        return new ConversationKey(parts[0], parts[1], parts[2]).sessionId(CONNECTION_ID);
    }

    private InboundMessage dm(String text, String messageId) {
        ConversationKey conversation = new ConversationKey(CHANNEL, ConversationKey.CHAT_TYPE_DM, "zhangsan");
        return new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT, conversation,
                new ChannelSender("zhangsan", "张三"),
                new ReplyHandle(CONNECTION_ID, CHANNEL, "zhangsan", ConversationKey.CHAT_TYPE_DM, "req_1"),
                text, "text", List.of(), messageId, payload(text), LocalDateTime.now());
    }

    private InboundMessage group(String text, String messageId) {
        ConversationKey conversation = new ConversationKey(CHANNEL, ConversationKey.CHAT_TYPE_GROUP,
                "wrchat_group");
        return new InboundMessage(CONNECTION_ID, TriggerMode.WECOM_AIBOT, conversation,
                new ChannelSender("lisi", "李四"),
                new ReplyHandle(CONNECTION_ID, CHANNEL, "wrchat_group", ConversationKey.CHAT_TYPE_GROUP, "req_2"),
                text, "text", List.of(), messageId, payload(text), LocalDateTime.now());
    }

    private String payload(String text) {
        return "{\"msgtype\":\"text\",\"text\":{\"content\":\"" + text + "\"}}";
    }
}
