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

import cn.xjbpm.rule.repository.ChannelMessageLogRepository;
import cn.xjbpm.rule.repository.entity.ChannelMessageLogEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * 通道消息流水：去重与审计同一张表承担。
 * <p>
 * 长连接断线恢复会重复投递同一条消息，不去重就会重复回答；重复投递本身不是错误，
 * 所以去重命中只记 info，不当异常处理。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChannelMessageLogService {

    public static final String DIRECTION_IN = "in";
    public static final String DIRECTION_OUT = "out";

    private final ChannelMessageLogRepository messageLogRepository;

    /**
     * 登记一条入站消息。
     *
     * @return true 表示首次见到、可以继续处理；false 表示重复投递
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public boolean recordInbound(InboundMessage message, String ownerId) {
        ChannelMessageLogEntity entity = new ChannelMessageLogEntity();
        entity.setConnectionId(message.connectionId());
        entity.setChannelType(message.channelType() == null ? "" : message.channelType().name());
        entity.setMessageId(message.messageId());
        entity.setConversationKey(message.conversation() == null ? null : message.conversation().key());
        entity.setDirection(DIRECTION_IN);
        // 入站文本是外部内容，原文留档但不进任何提示词拼接
        entity.setContent(message.payload());
        entity.setSource(ownerId);
        try {
            messageLogRepository.save(entity);
            return true;
        } catch (DataIntegrityViolationException e) {
            log.info("重复投递的消息已忽略: connectionId={}, messageId={}", message.connectionId(), message.messageId());
            return false;
        }
    }

    /**
     * 登记一条出站消息（回复或主动推送），messageId 由本地生成，因为通道不回传出站标识。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public void recordOutbound(Long connectionId, String channelType, String conversationKey, String content,
                               boolean success, String errorMessage, String source) {
        ChannelMessageLogEntity entity = new ChannelMessageLogEntity();
        entity.setConnectionId(connectionId);
        entity.setChannelType(channelType == null ? "" : channelType);
        entity.setMessageId("out:" + UUID.randomUUID());
        entity.setConversationKey(conversationKey);
        entity.setDirection(DIRECTION_OUT);
        entity.setContent(content);
        entity.setSuccess(success);
        entity.setErrorMessage(errorMessage);
        entity.setSource(source);
        try {
            messageLogRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            log.debug("出站消息流水写入冲突: connectionId={}", connectionId);
        }
    }
}
