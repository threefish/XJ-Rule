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

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话 → 待答交互的登记表。
 * <p>
 * 真正的等待队列在 AgentX 轮次运行上下文里，它按 interactionId 索引且只在进程内存中。
 * 微信消息里没有 interactionId，只有会话，所以本表负责补上「这个会话正卡在哪个交互上」这一跳。
 * <p>
 * 同时把标记写进会话表：进程重启后内存登记全丢，而会话表还留着上一轮的待答标记，
 * 两者对不上就是「问题已经随进程消失」——此时必须如实告诉用户，
 * 不能把回答塞进一个已经没人等的 ID，那样用户看着回复成功了、Agent 却还在超时降级。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PendingInteractionRegistry {

    private final ChannelConversationService conversationService;

    private final Map<String, PendingInteraction> byConversation = new ConcurrentHashMap<>();

    /**
     * 登记待答交互。一个会话同时只可能卡在一个交互上（Agent 是串行阻塞的），
     * 因此后来者直接覆盖，不需要处理并存。
     */
    public void register(PendingInteraction interaction) {
        byConversation.put(interaction.conversationKey(), interaction);
        conversationService.markPendingInteraction(interaction.connectionId(), interaction.conversationKey(),
                interaction.interactionId() + "|" + interaction.kind().name());
        log.info("登记待答交互: conversation={}, kind={}, interactionId={}",
                interaction.conversationKey(), interaction.kind(), interaction.interactionId());
    }

    public Optional<PendingInteraction> find(String conversationKey) {
        return conversationKey == null ? Optional.empty() : Optional.ofNullable(byConversation.get(conversationKey));
    }

    /**
     * 交互已有结果，清理内存登记与会话表标记。
     */
    public void clear(String conversationKey) {
        PendingInteraction removed = conversationKey == null ? null : byConversation.remove(conversationKey);
        if (removed != null) {
            conversationService.markPendingInteraction(removed.connectionId(), conversationKey, null);
        }
    }

    /**
     * 按类型清理：只有当前卡的就是这一类交互时才清除。
     * <p>
     * {@code approval_result} 这类结果事件不带 ID，若期间 Agent 已经推进到下一个问题，
     * 无条件清理会把新问题的登记一起抹掉，那条问题的答复就再也对不上号了。
     */
    public void clear(String conversationKey, PendingInteraction.Kind kind) {
        if (conversationKey == null) {
            return;
        }
        PendingInteraction current = byConversation.get(conversationKey);
        if (current != null && current.kind() != kind) {
            return;
        }
        clear(conversationKey);
    }

    /**
     * 会话表还留着待答标记、内存里却没有对应登记。
     * <p>
     * 只可能是进程重启或本实例从没跑过这一轮，此时等待方已经不在了，答案无处可去。
     */
    public boolean hasOrphanMarker(Long connectionId, String conversationKey) {
        if (conversationKey == null) {
            return false;
        }
        if (byConversation.containsKey(conversationKey)) {
            return false;
        }
        return conversationService.pendingInteractionOf(connectionId, conversationKey).isPresent();
    }

    /**
     * 孤儿标记消费后即清除，避免每条消息都被拦住。
     */
    public void consumeOrphanMarker(Long connectionId, String conversationKey) {
        conversationService.markPendingInteraction(connectionId, conversationKey, null);
        log.info("清理失效的待答标记: connectionId={}, conversation={}", connectionId, conversationKey);
    }

    public int size() {
        return byConversation.size();
    }
}
