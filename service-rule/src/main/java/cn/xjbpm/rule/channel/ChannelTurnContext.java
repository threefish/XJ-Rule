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
 * 一次 IM 对话轮的上下文：会话在哪、回复发到哪、以谁的身份执行。
 * <p>
 * 会话 ID 由会话键确定性派生，所以微信里的一轮和 Web 端 {@code /AgentX} 打开的是同一条转轮；
 * 这也是刻意不使用随机 UUID 的原因。
 *
 * @param connectionId 连接ID
 * @param channelType  通道类型
 * @param conversation 会话键
 * @param handle       回复句柄（含一次性回调凭据）
 * @param ownerId      映射后的平台账号，执行身份与配额都归它
 * @param sender       实际发言人（群聊与 ownerId 不同；单聊就是 ownerId 对应的成员）
 * @param text         入站文本，媒体消息可为空串
 * @param media        入站媒体（图片/文件）
 * @param msgType      通道侧消息类型
 * @param messageId    通道侧消息ID，用于去重与流水
 * @param receivedAt   入站时间
 * @author 黄川 huchuc@vip.qq.com
 */
public record ChannelTurnContext(Long connectionId, TriggerMode channelType, ConversationKey conversation,
                                 ReplyHandle handle, String ownerId, ChannelSender sender, String text,
                                 List<InboundMedia> media, String msgType, String messageId,
                                 LocalDateTime receivedAt) {

    public ChannelTurnContext {
        media = media == null ? List.of() : List.copyOf(media);
    }

    public String conversationKey() {
        return conversation.key();
    }

    /**
     * Agent 会话 ID，与 {@code ChannelConversationEntity.session_id} 同源
     */
    public String sessionId() {
        return conversation.sessionId(connectionId);
    }

    public boolean isGroup() {
        return conversation.isGroup();
    }
}
