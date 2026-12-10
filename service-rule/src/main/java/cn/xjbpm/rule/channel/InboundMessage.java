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

import cn.xjbpm.rule.node.enums.TriggerMode;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 归一化入站消息：所有 IM 通道进平台前都先变成它。
 * <p>
 * payload 沿用通道原始的业务体 JSON，规则流过滤与取值因此与 MQ 路径完全一致；
 * 会话与回复句柄是通道层补充的能力，MQ/HTTP 类触发没有它们，走原有 dispatch(connectionId, message) 即可。
 *
 * @param connectionId  连接ID
 * @param channelType   通道类型
 * @param conversation  会话标识
 * @param sender        发送者
 * @param reply         回复句柄
 * @param text          文本内容，非文本消息为 null
 * @param msgType       通道消息类型原文，用于语音/图片等降级提示
 * @param media         入站媒体（图片/文件），无媒体时为空列表
 * @param messageId     通道消息ID，兼作去重键
 * @param payload       原始业务体 JSON，作为规则流入参
 * @param receivedAt    接收时间
 * @author 黄川 huchuc@vip.qq.com
 */
public record InboundMessage(Long connectionId,
                             TriggerMode channelType,
                             ConversationKey conversation,
                             ChannelSender sender,
                             ReplyHandle reply,
                             String text,
                             String msgType,
                             List<InboundMedia> media,
                             String messageId,
                             String payload,
                             LocalDateTime receivedAt) {

    public InboundMessage {
        media = media == null ? List.of() : List.copyOf(media);
    }

    public boolean hasConversation() {
        return conversation != null && reply != null;
    }

    public boolean hasMedia() {
        return !media.isEmpty();
    }
}
