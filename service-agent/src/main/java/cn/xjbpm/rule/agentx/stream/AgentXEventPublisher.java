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

import java.time.LocalDateTime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 统一事件出口：语义事件先落库再广播，增量事件只广播。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXEventPublisher {

    private final AgentXEventStore eventStore;
    private final AgentXStreamRegistry streamRegistry;
    private final AgentXEventObserverRegistry observerRegistry;
    private final ObjectMapper objectMapper;

    public AgentXEventRecord emit(String sessionId, String turnId, String type, Map<String, Object> payload) {
        if (AgentXEventType.persistent(type)) {
            AgentXEventRecord record = eventStore.append(sessionId, turnId, type, payload);
            streamRegistry.publish(record);
            observerRegistry.dispatch(record);
            return record;
        }
        AgentXEventRecord record = new AgentXEventRecord(null, sessionId, turnId, type, writeJson(payload), LocalDateTime.now());
        streamRegistry.publish(record);
        observerRegistry.dispatch(record);
        return record;
    }

    private String writeJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload == null ? Map.of() : payload);
        } catch (JsonProcessingException e) {
            log.warn("AgentX 增量事件序列化失败: {}", e.getMessage());
            return "{}";
        }
    }
}
