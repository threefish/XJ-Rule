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
package cn.xjbpm.rule.agentx.session;

import cn.xjbpm.rule.repository.AgentXMessageRepository;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * UI 消息投影的写入与读取。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class AgentXMessageService {

    private final AgentXMessageRepository messageRepository;

    @Transactional(rollbackFor = Exception.class)
    public AgentXMessageEntity append(String sessionId, String turnId, String role, String content, String blocksJson) {
        return append(sessionId, turnId, role, content, blocksJson, AgentXMessageEntity.KIND_CHAT);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXMessageEntity append(String sessionId, String turnId, String role, String content,
                                      String blocksJson, String kind) {
        AgentXMessageEntity entity = new AgentXMessageEntity();
        entity.setSessionId(sessionId);
        entity.setTurnId(turnId);
        entity.setRole(role);
        entity.setKind(kind == null ? AgentXMessageEntity.KIND_CHAT : kind);
        entity.setContent(content);
        entity.setBlocksJson(blocksJson);
        entity.setCreateTime(LocalDateTime.now());
        return messageRepository.save(entity);
    }

    /** 批量改写消息种类，用于插话在回合结束时回标「未生效」。 */
    @Transactional(rollbackFor = Exception.class)
    public void markKind(List<Long> messageIds, String kind) {
        if (messageIds == null || messageIds.isEmpty()) {
            return;
        }
        List<AgentXMessageEntity> entities = messageRepository.findByIdIn(messageIds);
        for (AgentXMessageEntity entity : entities) {
            entity.setKind(kind);
        }
        messageRepository.saveAll(entities);
    }

    /** 按压缩边界回标：id 不大于边界的投影行都已被摘要替代（不含摘要行本身）。 */
    @Transactional(rollbackFor = Exception.class)
    public int markCompressedBefore(String sessionId, Long boundaryId) {
        List<AgentXMessageEntity> entities = before(sessionId, boundaryId, true);
        int updated = 0;
        for (AgentXMessageEntity entity : entities) {
            if (!Boolean.TRUE.equals(entity.getCompressed())) {
                entity.setCompressed(true);
                updated++;
            }
        }
        if (updated > 0) {
            messageRepository.saveAll(entities);
        }
        return updated;
    }

    /** 取 id 小于边界（即含边界本身之前）的消息，用于确定压缩区间。 */
    public List<AgentXMessageEntity> before(String sessionId, Long boundaryId, boolean includeBoundary) {
        if (boundaryId == null) {
            return List.of();
        }
        List<AgentXMessageEntity> list = includeBoundary
                ? messageRepository.findBySessionIdAndIdLessThanOrderByIdAsc(sessionId, boundaryId + 1)
                : messageRepository.findBySessionIdAndIdLessThanOrderByIdAsc(sessionId, boundaryId);
        return list.stream()
                .filter(entity -> !AgentXMessageEntity.KIND_SUMMARY.equals(entity.getKind()))
                .toList();
    }

    /** 追加一条压缩摘要消息投影。 */
    @Transactional(rollbackFor = Exception.class)
    public AgentXMessageEntity appendSummary(String sessionId, String turnId, String content, String blocksJson) {
        return append(sessionId, turnId, AgentXMessageEntity.ROLE_SYSTEM, content, blocksJson,
                AgentXMessageEntity.KIND_SUMMARY);
    }

    /** 撤回未送达的插话：只删除本会话中仍是插话种类的消息投影行。 */
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteInterjection(String sessionId, Long messageId) {
        if (messageId == null) {
            return false;
        }
        return messageRepository.findById(messageId)
                .filter(entity -> sessionId.equals(entity.getSessionId()))
                .filter(entity -> AgentXMessageEntity.KIND_INTERJECTION.equals(entity.getKind()))
                .map(entity -> {
                    messageRepository.delete(entity);
                    return true;
                })
                .orElse(false);
    }

    /** 按时间正序返回最近 limit 条。 */
    public List<AgentXMessageEntity> recent(String sessionId, int limit) {
        List<AgentXMessageEntity> desc = messageRepository.findTop200BySessionIdOrderByIdDesc(sessionId);
        List<AgentXMessageEntity> picked = desc.stream().limit(Math.max(1, limit)).toList();
        List<AgentXMessageEntity> ordered = new ArrayList<>(picked);
        Collections.reverse(ordered);
        return ordered;
    }

    public List<AgentXMessageEntity> all(String sessionId) {
        return messageRepository.findBySessionIdOrderByIdAsc(sessionId);
    }
}
