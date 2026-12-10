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

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/**
 * 会话标识：通道类型 + 会话主体 + 单聊/群聊。
 * <p>
 * 群聊以群标识作为主体，整群共享同一条上下文线；单聊以发送者作为主体。
 * 会话 ID 由主体确定性派生，同一条 IM 会话始终对应同一个 AgentX 会话。
 *
 * @param channelType 通道类型，取 TriggerMode 名称
 * @param chatType    dm 或 group
 * @param subjectId   会话主体标识（群聊为群ID，单聊为用户ID）
 * @author 黄川 huchuc@vip.qq.com
 */
public record ConversationKey(String channelType, String chatType, String subjectId) {

    public static final String CHAT_TYPE_DM = "dm";
    public static final String CHAT_TYPE_GROUP = "group";

    public boolean isGroup() {
        return CHAT_TYPE_GROUP.equals(chatType);
    }

    /**
     * 会话唯一键，落库与内存索引都用它
     */
    public String key() {
        return channelType + ":" + chatType + ":" + subjectId;
    }

    /**
     * 可长期复用的回复寻址标识。
     * <p>
     * 会话主体本来就是按「群标识或发送者」二选一派生的，它正好也是通道侧的会话地址：
     * 群聊是群 chatid，单聊是发送者 userid。没有第二个地址来源，就不会出现
     * 「落库的地址和寻址用的地址不一致」这类问题。
     */
    public String durableAddress() {
        return subjectId;
    }

    /**
     * 派生 AgentX 会话 ID：确定性 UUID（agentx_session.session_id 为 varchar(36)）。
     * <p>
     * 用 nameUUIDFromBytes 而不是拼字符串：格式天然满足主键长度，且不把第三方原始 ID
     * 暴露到会话标识里。
     *
     * @param connectionId 连接ID
     */
    public String sessionId(Long connectionId) {
        String seed = "im|" + channelType.toLowerCase(Locale.ROOT) + "|" + chatType + "|"
                + connectionId + "|" + subjectId;
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
