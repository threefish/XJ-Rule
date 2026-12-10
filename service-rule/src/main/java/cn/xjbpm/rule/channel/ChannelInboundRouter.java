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
import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.repository.entity.ChannelIdentityEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * IM 入站唯一入口：一条微信消息进来后依次过这几道门，顺序是有讲究的。
 * <ol>
 *   <li>按 msgid 去重——长连接重连会重复投递，不去重就重复回答。</li>
 *   <li>控制指令优先于待答交互：用户正被一个问题卡住时打「停止」，
 *       若先按答复解析会得到「请回复编号」，等于把明确的停止意图吞了。</li>
 *   <li>待答交互优先于路由匹配：路由的过滤条件是为「起新话题」设计的，
 *       回答「1」「2,4」通常不满足它；先匹配会让答案被当成新消息、问题反而没人答。</li>
 *   <li>规则流目标与身份无关，照常执行；智能助手目标才要求归属，因为它读的是个人数据。</li>
 *   <li>会话轮次互斥：一轮要跑几分钟，同一条会话并发开两轮会把上下文写岔。</li>
 * </ol>
 * 未绑定发送者只拿到配对码，不开对话轮次；群聊按整群共享一条上下文线，转轮归路由上指定的责任人。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelInboundRouter {

    private final ChannelMessageLogService messageLogService;
    private final ChannelIdentityService identityService;
    private final ChannelConversationService conversationService;
    private final PendingInteractionRegistry interactionRegistry;
    private final ChannelInteractionHandler interactionHandler;
    private final ConversationTurnGuard turnGuard;
    private final ChannelReplyRegistry replyRegistry;
    private final ChannelProperties channelProperties;
    private final MessageDispatcher messageDispatcher;
    private final AgentDispatchWorker agentDispatchWorker;

    /**
     * 只在「本轮确实有东西要停」时才拦这几个词，避免空闲群里一句普通的「取消」被吃掉
     */
    private static final Set<String> STOP_COMMANDS = Set.of("停止", "停", "取消", "stop", "cancel");

    private static final long MILLIS_PER_MINUTE = 60_000L;

    /**
     * 处理一条归一化入站消息。任何异常都不向外抛：回调线程不能因为业务失败而断开长连接。
     */
    public void route(InboundMessage message) {
        if (message == null || message.connectionId() == null) {
            return;
        }
        if (message.conversation() == null) {
            // 没有会话概念（MQ 等触发）：保持接线前的行为
            messageDispatcher.dispatch(message.connectionId(), message.payload());
            return;
        }
        try {
            handle(message);
        } catch (Exception e) {
            log.error("处理通道入站消息失败: connectionId={}, conversation={}, error={}",
                    message.connectionId(), message.conversation().key(), e.getMessage(), e);
            reply(message, "这条消息处理时出错了，可以重新发一次。");
        }
    }

    private void handle(InboundMessage message) {
        Long connectionId = message.connectionId();
        String conversationKey = message.conversation().key();
        // 绑定关系先查再记流水：流水要留下「这条消息来自谁、算在谁头上」，
        // 而去重仍排在任何回复动作之前，重复投递不会多回一条
        Optional<ChannelIdentityEntity> identity = identityService.resolve(connectionId,
                message.sender() == null ? null : message.sender().channelUserId());
        String boundOwner = identity.map(ChannelIdentityEntity::getOwnerId).orElse(null);
        if (!messageLogService.recordInbound(message, boundOwner)) {
            return;
        }
        ChannelReplyPort port = replyRegistry.find(message.channelType());
        if (port == null) {
            log.warn("通道没有回复出口，仅执行规则流: connectionId={}, channelType={}",
                    connectionId, message.channelType());
        }
        if (channelProperties.isEchoMode()) {
            log.info("回声模式（不执行规则流与智能助手）: connectionId={}, conversation={}",
                    connectionId, conversationKey);
            send(port, message, "收到: " + (message.text() == null ? message.msgType() : message.text()));
            return;
        }
        if (isStopCommand(message.text()) && isBusy(message)) {
            stopTurn(connectionId, conversationKey, port, message);
            return;
        }
        if (answerPendingInteraction(connectionId, conversationKey, port, message)) {
            return;
        }
        List<RouteSubscriber> matched = messageDispatcher.matchRoutes(connectionId, message.payload());
        if (matched.isEmpty()) {
            log.debug("入站消息未命中路由: connectionId={}, conversation={}", connectionId, conversationKey);
            return;
        }
        Set<String> flowKeys = messageDispatcher.flowKeysOf(matched);
        if (!flowKeys.isEmpty()) {
            messageDispatcher.executeFlows(connectionId, message.payload(), flowKeys);
        }
        RouteSubscriber agentRoute = matched.stream().filter(RouteSubscriber::isAgentTarget).findFirst().orElse(null);
        if (agentRoute == null) {
            // 规则流是异步执行、没有回程通道：只命中 FLOW 时必须给用户一个「已受理」，
            // 否则微信侧完全静默，用户会以为消息没发出去而重复发送
            if (!flowKeys.isEmpty()) {
                send(port, message, "已收到，规则流已开始执行。执行结果可在 Web 端查看执行记录。");
            }
            return;
        }
        startAgentTurn(message, port, boundOwner, agentRoute);
    }

    /**
     * 有在等的交互就把它答掉，并因此不再开新轮。
     *
     * @return true 表示本条消息已作为答复消费
     */
    private boolean answerPendingInteraction(Long connectionId, String conversationKey,
                                             ChannelReplyPort port, InboundMessage message) {
        Optional<PendingInteraction> pending = interactionRegistry.find(conversationKey);
        if (pending.isPresent()) {
            String reply = interactionHandler.resolve(pending.get(), message.text());
            log.info("入站消息按待答交互消费: conversation={}, kind={}, interactionId={}",
                    conversationKey, pending.get().kind(), pending.get().interactionId());
            send(port, message, reply);
            return true;
        }
        // 会话表留着待答标记但内存没有登记：等待方随进程重启消失了，答案无处可去
        if (interactionRegistry.hasOrphanMarker(connectionId, conversationKey)) {
            interactionRegistry.consumeOrphanMarker(connectionId, conversationKey);
            log.info("会话上的待答标记已失效: connectionId={}, conversation={}", connectionId, conversationKey);
            send(port, message, "上一个问题已经失效（服务重启或超时），请重新发起。");
            return true;
        }
        return false;
    }

    private void startAgentTurn(InboundMessage message, ChannelReplyPort port,
                                String boundOwner, RouteSubscriber route) {
        Long connectionId = message.connectionId();
        ConversationKey conversation = message.conversation();
        String conversationKey = conversation.key();
        if (port == null) {
            log.warn("智能助手目标需要回复出口，当前通道没有: connectionId={}, channelType={}",
                    connectionId, message.channelType());
            return;
        }
        if ((message.text() == null || message.text().isBlank()) && !message.hasMedia()) {
            // 语音/图文混排没有可用的文字内容，说清楚等什么，别静默吞掉
            send(port, message, "暂时只支持文字、图片和文件提问，你的" + typeLabel(message.msgType())
                    + "我这边读不到内容。");
            return;
        }
        String execOwner = executionOwner(message, boundOwner, route, port);
        if (execOwner == null) {
            return;
        }
        ChannelTurnContext context = new ChannelTurnContext(connectionId, message.channelType(), conversation,
                message.reply(), execOwner, message.sender(),
                message.text() == null ? null : message.text().strip(), message.media(), message.msgType(),
                message.messageId(), message.receivedAt());
        conversationService.upsert(message, execOwner, message.receivedAt());
        long staleMillis = Math.max(1, channelProperties.getTurnStaleAfterMinutes()) * MILLIS_PER_MINUTE;
        if (!turnGuard.tryAcquire(conversationKey, staleMillis)) {
            log.info("会话上一轮还在跑，本条消息排队提示: conversation={}", conversationKey);
            send(port, message, "上一条还在处理中，处理完我会在同一个会话里回复。");
            return;
        }
        agentDispatchWorker.start(context, route, port, () -> turnGuard.release(conversationKey));
    }

    /**
     * 本轮以谁的身份跑：单聊是发送者绑定的账号，群聊是路由上指定的责任人。
     * 拿不到归属就不开轮：全链路按 owner 隔离，宁可回一句话，也不让陌生发送者借用别人的数据。
     */
    private String executionOwner(InboundMessage message, String boundOwner, RouteSubscriber route,
                                  ChannelReplyPort port) {
        if (message.conversation().isGroup()) {
            String owner = AgentRouteConfig.parse(route.getAgentConfig()).ownerIdOrNull();
            if (owner == null) {
                log.warn("群路由缺少责任人: connectionId={}, routeId={}, group={}",
                        message.connectionId(), route.getRouteId(), message.conversation().subjectId());
                send(port, message, "这个群绑定的智能助手路由还没指定责任人，"
                        + "请在管理台的路由配置里指定后再来。");
                return null;
            }
            return owner;
        }
        if (boundOwner != null && !boundOwner.isBlank()) {
            return boundOwner;
        }
        issuePairingCode(message, port);
        return null;
    }

    private void issuePairingCode(InboundMessage message, ChannelReplyPort port) {
        Long connectionId = message.connectionId();
        if (message.sender() == null || !message.sender().valid()) {
            log.warn("入站消息没有发送者标识，无法生成配对码: connectionId={}", connectionId);
            send(port, message, "第一次见到你，但我拿不到你的账号标识，没法生成配对码。");
            return;
        }
        String code = identityService.issuePairingCode(connectionId, message.channelType().name(),
                message.sender().channelUserId(), message.sender().displayName());
        log.info("未绑定发送者已收到配对码: connectionId={}, channelUserId={}",
                connectionId, message.sender().channelUserId());
        send(port, message, "第一次见面，先绑定一下平台账号：请在个人中心「聊天账号绑定」里输入配对码 "
                + code + "（" + channelProperties.getPairingTtlHours() + " 小时内有效）。绑定后我才会开始回答。");
    }

    private void stopTurn(Long connectionId, String conversationKey, ChannelReplyPort port, InboundMessage message) {
        String sessionId = message.conversation().sessionId(connectionId);
        PendingInteraction pending = interactionRegistry.find(conversationKey).orElse(null);
        if (pending != null) {
            // 挂起中的审批/提问先回填「拒绝/停止」，否则只取消会报「当前回合等待确认」
            interactionHandler.stop(pending);
        } else {
            agentDispatchWorker.stopSession(sessionId);
        }
        turnGuard.release(conversationKey);
        log.info("IM 侧停止本轮: connectionId={}, conversation={}, sessionId={}, pending={}",
                connectionId, conversationKey, sessionId, pending == null ? null : pending.kind());
        send(port, message, "已停止本轮。");
    }

    private boolean isBusy(InboundMessage message) {
        return turnGuard.isRunning(message.conversation().key())
                || agentDispatchWorker.isBusy(message.conversation().sessionId(message.connectionId()));
    }

    private boolean isStopCommand(String text) {
        if (text == null) {
            return false;
        }
        return STOP_COMMANDS.contains(text.strip().toLowerCase());
    }

    private String typeLabel(String msgType) {
        if (msgType == null || msgType.isBlank()) {
            return "消息";
        }
        return switch (msgType.toLowerCase()) {
            case "voice", "audio" -> "语音";
            case "image", "picture" -> "图片";
            case "file" -> "文件";
            case "video" -> "视频";
            case "mixed", "richtext", "rich_text" -> "图文混排";
            default -> msgType;
        };
    }

    /**
     * 回一句话：有本轮回调句柄就收尾在气泡里，否则走主动推送。
     * <p>
     * 出站流水由回复出口记录，这里不重复记，否则一条回复两行账。
     */
    private void send(ChannelReplyPort port, InboundMessage message, String text) {
        if (port == null || text == null) {
            return;
        }
        Long connectionId = message.connectionId();
        String conversationKey = message.conversation() == null ? null : message.conversation().key();
        boolean sent;
        try {
            sent = port.replyText(message.reply(), null, text);
        } catch (Exception e) {
            log.warn("通道回复发送异常: connectionId={}, conversation={}, error={}",
                    connectionId, conversationKey, e.getMessage());
            return;
        }
        if (!sent) {
            log.warn("通道回复未送达: connectionId={}, conversation={}", connectionId, conversationKey);
        }
    }

    private void reply(InboundMessage message, String text) {
        if (message.conversation() == null) {
            return;
        }
        send(replyRegistry.find(message.channelType()), message, text);
    }
}
