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
package cn.xjbpm.rule.agentx.stream;

import cn.xjbpm.rule.repository.AgentXEventRepository;
import cn.xjbpm.rule.repository.entity.AgentXEventEntity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 语义事件的落库与重放。
 * <p>
 * seq 由数据库自增分配，单库内严格单调；前端按 {@code seq > lastSeq} 幂等应用即可去重。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXEventStore {

    private final AgentXEventRepository repository;
    private final ObjectMapper objectMapper;

    @Transactional(rollbackFor = Exception.class)
    public AgentXEventRecord append(String sessionId, String turnId, String type, Map<String, Object> payload) {
        AgentXEventEntity entity = new AgentXEventEntity();
        entity.setSessionId(sessionId);
        entity.setTurnId(turnId);
        entity.setType(type);
        entity.setPayload(writeJson(payload));
        entity.setCreateTime(LocalDateTime.now());
        AgentXEventEntity saved = repository.save(entity);
        return new AgentXEventRecord(saved.getSeq(), sessionId, turnId, type, saved.getPayload(), saved.getCreateTime());
    }

    /** 按 seq 升序返回 after 之后的事件；limit 兜底防止一次重放过多。 */
    public List<AgentXEventRecord> replay(String sessionId, Long after, int limit) {
        long cursor = after == null || after < 0 ? 0L : after;
        return repository
                .findBySessionIdAndSeqGreaterThanOrderBySeqAsc(sessionId, cursor, PageRequest.of(0, Math.max(1, limit)))
                .stream()
                .map(e -> new AgentXEventRecord(e.getSeq(), e.getSessionId(), e.getTurnId(), e.getType(), e.getPayload(), e.getCreateTime()))
                .toList();
    }

    /** 最近 N 条语义事件（升序），用于快照重建工具卡与审批卡。 */
    public List<AgentXEventRecord> recent(String sessionId, int limit) {
        List<AgentXEventEntity> rows = repository.findBySessionIdOrderBySeqDesc(
                sessionId, PageRequest.of(0, Math.max(1, limit)));
        List<AgentXEventRecord> records = new java.util.ArrayList<>(rows.size());
        for (int i = rows.size() - 1; i >= 0; i--) {
            AgentXEventEntity e = rows.get(i);
            records.add(new AgentXEventRecord(e.getSeq(), e.getSessionId(), e.getTurnId(),
                    e.getType(), e.getPayload(), e.getCreateTime()));
        }
        return records;
    }

    /** 某一轮最后一条指定类型的语义事件，用于恢复 HITL 挂起所需的 toolCalls。 */
    public java.util.Optional<AgentXEventRecord> lastEvent(String sessionId, String turnId, String type) {
        return repository.findFirstBySessionIdAndTurnIdAndTypeOrderBySeqDesc(sessionId, turnId, type)
                .map(e -> new AgentXEventRecord(e.getSeq(), e.getSessionId(), e.getTurnId(),
                        e.getType(), e.getPayload(), e.getCreateTime()));
    }

    public long lastSeq(String sessionId) {
        Long max = repository.findMaxSeq(sessionId);
        return max == null ? 0L : max;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteBySession(String sessionId) {
        repository.deleteBySessionId(sessionId);
    }

    private String writeJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            log.warn("AgentX 事件序列化失败，降级为空对象: {}", e.getMessage());
            return "{}";
        }
    }
}
