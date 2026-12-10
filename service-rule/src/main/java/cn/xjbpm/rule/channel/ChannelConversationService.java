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

import cn.xjbpm.rule.repository.ChannelConversationRepository;
import cn.xjbpm.rule.repository.entity.ChannelConversationEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 通道会话状态。
 * <p>
 * 这里只持久化「可长期复用」的字段。一次性回复凭据（req_id 之类）出这一轮就失效，
 * 落库等于制造一个看起来可用、实则发不出去的地址，所以禁止写入本表。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChannelConversationService {

    private final ChannelConversationRepository conversationRepository;

    /**
     * 主动推送的目标会话：寻址用长期句柄，互斥与会话归属用会话键。
     *
     * @param conversation 会话键（由落库的通道类型/形态/主体重建，与入站时同一个键）
     * @param handle       只含长期地址的回复句柄，一次性凭据本来就不落库
     */
    public record ProactiveAddress(ConversationKey conversation, ReplyHandle handle) {
    }

    /**
     * 建立或更新会话。
     * <p>
     * durableChatId 用观察时间做「最新胜出」守卫：更旧（或为空）的观察不得覆盖在用的会话地址，
     * 否则一条迟到的旧消息就能把可用地址刷没。
     *
     * @param message   入站消息
     * @param ownerId   本轮转发的平台账号
     * @param observedAt 本条消息在通道侧的产生时间
     */
    @Transactional(rollbackFor = Exception.class)
    public ChannelConversationEntity upsert(InboundMessage message, String ownerId, LocalDateTime observedAt) {
        ConversationKey key = message.conversation();
        LocalDateTime at = observedAt == null ? LocalDateTime.now() : observedAt;
        ChannelConversationEntity entity = conversationRepository
                .findByConnectionIdAndConversationKey(message.connectionId(), key.key())
                .orElseGet(() -> create(message, key));
        entity.setOwnerId(ownerId);
        entity.setSessionId(key.sessionId(message.connectionId()));
        if (entity.getTitle() == null || entity.getTitle().isBlank()) {
            entity.setTitle(defaultTitle(message));
        }
        String durableChatId = message.reply() == null ? null : message.reply().durableChatId();
        if (durableChatId != null && !durableChatId.isBlank()
                && (entity.getDurableChatIdAt() == null || !at.isBefore(entity.getDurableChatIdAt()))) {
            entity.setDurableChatId(durableChatId);
            entity.setDurableChatIdAt(at);
        }
        try {
            return conversationRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            // 同一会话的两条消息并发到达：唯一键输的一方直接复用已存在的行
            log.debug("会话并发创建冲突，复用已存在记录: connectionId={}, key={}", message.connectionId(), key.key());
            return conversationRepository.findByConnectionIdAndConversationKey(message.connectionId(), key.key())
                    .orElseThrow(() -> e);
        }
    }

    /**
     * 记录待答交互，用于重启后识别「问题已经随进程消失」的情况。
     */
    @Transactional(rollbackFor = Exception.class)
    public void markPendingInteraction(Long connectionId, String conversationKey, String interaction) {
        conversationRepository.findByConnectionIdAndConversationKey(connectionId, conversationKey).ifPresent(entity -> {
            entity.setPendingInteraction(interaction);
            conversationRepository.save(entity);
        });
    }

    /**
     * 会话上遗留的待答交互标记，只用于识别「等待方已经不在了」的情况。
     */
    public Optional<String> pendingInteractionOf(Long connectionId, String conversationKey) {
        return conversationRepository.findByConnectionIdAndConversationKey(connectionId, conversationKey)
                .map(ChannelConversationEntity::getPendingInteraction)
                .filter(marker -> marker != null && !marker.isBlank());
    }

    /**
     * 异步任务结束时按 Agent 会话 ID 找回能长期回复的地址。
     * <p>
     * 用落库的 sessionId 反查而不是重新派生：会话 ID 的派生规则一旦调整，重新派生就会指向另一条转轮，
     * 推送就会发进没等结果的另一个会话里。
     *
     * @return 会话不是 IM 来的、或还没观察到可寻址标识时返回 empty
     */
    public Optional<ProactiveAddress> proactiveAddressBySession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return conversationRepository.findBySessionId(sessionId).flatMap(this::addressOf);
    }

    /**
     * @return 没有可长期寻址的会话标识时返回 empty——这种会话只能落库，不能主动推送
     */
    private Optional<ProactiveAddress> addressOf(ChannelConversationEntity entity) {
        String durableChatId = entity.getDurableChatId();
        if (durableChatId == null || durableChatId.isBlank()) {
            return Optional.empty();
        }
        ConversationKey conversation = new ConversationKey(entity.getChannelType(), entity.getChatType(),
                entity.getChannelSubjectId());
        ReplyHandle handle = new ReplyHandle(entity.getConnectionId(), entity.getChannelType(),
                durableChatId, entity.getChatType(), null);
        return Optional.of(new ProactiveAddress(conversation, handle));
    }

    /**
     * 异步任务（定时推送、审批通知）只认会话键时取 Agent 会话 ID。
     * <p>
     * 这里必须用落库的值而不是重新派生：会话 ID 的派生规则一旦调整，
     * 重新派生就会指向另一条转轮，推送就会写进别人的历史里。
     *
     * @return 会话不存在时返回 empty
     */
    public Optional<String> sessionIdOf(Long connectionId, String conversationKey) {
        return conversationRepository.findByConnectionIdAndConversationKey(connectionId, conversationKey)
                .map(ChannelConversationEntity::getSessionId)
                .filter(sessionId -> sessionId != null && !sessionId.isBlank());
    }

    public List<ChannelConversationEntity> listByOwner(String ownerId) {
        return conversationRepository.findAllByOwnerIdOrderByIdDesc(ownerId);
    }

    private ChannelConversationEntity create(InboundMessage message, ConversationKey key) {
        ChannelConversationEntity entity = new ChannelConversationEntity();
        entity.setConnectionId(message.connectionId());
        entity.setChannelType(key.channelType());
        entity.setConversationKey(key.key());
        entity.setChatType(key.chatType());
        entity.setChannelSubjectId(key.subjectId());
        return entity;
    }

    private String defaultTitle(InboundMessage message) {
        ConversationKey key = message.conversation();
        String who = key.isGroup() ? "群聊" : (message.sender() == null ? "单聊" : message.sender().displayName());
        return key.channelType() + " · " + (who == null || who.isBlank() ? key.subjectId() : who);
    }
}
