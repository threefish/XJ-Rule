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

/**
 * 回复句柄中「可长期复用」与「一次性」两部分的分界。
 * <p>
 * chatId 一类是按会话寻址的持久标识，可以落库；reqId 一类是当条消息的回复凭据，
 * 出这一轮就作废——把它持久化，就会得到一个「看着还能用其实早已失效」的地址，
 * 这是最难排查的一类故障。因此句柄只在内存里随消息传递，落库只允许写 {@link #durableChatId()}。
 *
 * @param connectionId 连接ID，回复出口按它找到活着的客户端
 * @param channelType  通道类型
 * @param durableChatId 会话寻址标识（可持久化）
 * @param chatType     会话形态 dm 或 group，主动推送时需要它决定寻址方式（可持久化）
 * @param reqId        一次性回复凭据（禁止持久化）
 * @author 黄川 huchuc@vip.qq.com
 */
public record ReplyHandle(Long connectionId, String channelType, String durableChatId, String chatType, String reqId) {

    public boolean canStreamReply() {
        return reqId != null && !reqId.isBlank();
    }

    public boolean isGroup() {
        return ConversationKey.CHAT_TYPE_GROUP.equals(chatType);
    }

    public boolean hasDurableAddress() {
        return durableChatId != null && !durableChatId.isBlank();
    }
}
