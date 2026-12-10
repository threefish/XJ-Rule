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

package cn.xjbpm.rule.consumer;

import cn.xjbpm.rule.channel.ChannelInboundRouter;
import cn.xjbpm.rule.channel.InboundMessage;
import cn.xjbpm.rule.channel.wecom.WeComAiBotFrames;
import cn.xjbpm.rule.channel.wecom.WeComImChannelAdapter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 企业微信智能机器人消息回调消费者。
 * <p>
 * 帧先归一化成 {@link InboundMessage}（含会话与一次性回复句柄），再交给通道入站入口：
 * 规则流目标仍以回调 body 那段 JSON 作为流程变量，与钉钉、飞书保持一致；
 * 区别是这里多了「能否回到同一个会话」这一层能力。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequiredArgsConstructor
public class WeComAiBotMsgCallbackConsumer {

    private final Long connectionId;
    private final ChannelInboundRouter inboundRouter;

    public void onFrame(WeComAiBotFrames.Frame frame) {
        InboundMessage message = WeComImChannelAdapter.toInbound(connectionId, frame);
        if (message == null) {
            return;
        }
        log.info("企微机器人收到消息: connectionId={}, conversation={}, msgid={}, msgtype={}",
                connectionId, message.conversation().key(), message.messageId(), message.msgType());
        inboundRouter.route(message);
    }
}
