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

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 会话流管理与单轮内存缓冲。
 * <p>
 * 订阅时先注册再重放：并发到达的实时事件可能先于历史事件抵达前端，因此前端必须按
 * {@code seq} 幂等应用（只接受大于已应用游标的事件）。这样无需在服务端持锁排序。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class AgentXStreamRegistry {

    private final AgentXEventStore eventStore;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;

    private final Map<String, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final Map<String, AgentXTurnBuffer> buffers = new ConcurrentHashMap<>();
    private final ScheduledExecutorService heartbeatExecutor;

    public AgentXStreamRegistry(AgentXEventStore eventStore, AgentXProperties properties,
                                ObjectMapper objectMapper) {
        this.eventStore = eventStore;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "agentx-sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        this.heartbeatExecutor.scheduleAtFixedRate(this::heartbeat, 15, 15, TimeUnit.SECONDS);
    }

    public AgentXTurnBuffer buffer(String turnId) {
        return buffers.computeIfAbsent(turnId,
                key -> new AgentXTurnBuffer(properties.getCheckpointIntervalMs(), properties.getCheckpointBytes()));
    }

    public AgentXTurnBuffer findBuffer(String turnId) {
        return turnId == null ? null : buffers.get(turnId);
    }

    public void releaseBuffer(String turnId) {
        if (turnId != null) {
            buffers.remove(turnId);
        }
    }

    /** 订阅会话事件流；after 为空时只接收后续实时事件。 */
    public SseEmitter subscribe(String sessionId, Long after) {
        SseEmitter emitter = new SseEmitter(properties.getSseTimeoutMs());
        register(sessionId, emitter);
        emitter.onCompletion(() -> unregister(sessionId, emitter));
        emitter.onTimeout(() -> unregister(sessionId, emitter));
        emitter.onError(error -> unregister(sessionId, emitter));
        List<AgentXEventRecord> replay = eventStore.replay(sessionId, after, properties.getReplayLimit());
        for (AgentXEventRecord record : replay) {
            if (!send(emitter, record)) {
                break;
            }
        }
        return emitter;
    }

    /** 广播事件；增量事件 seq 可能为空。 */
    public void publish(AgentXEventRecord record) {
        Set<SseEmitter> targets = emitters.get(record.sessionId());
        if (targets == null || targets.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : targets) {
            if (!send(emitter, record)) {
                unregister(record.sessionId(), emitter);
            }
        }
    }

    public void closeSession(String sessionId) {
        Set<SseEmitter> targets = emitters.remove(sessionId);
        if (targets == null) {
            return;
        }
        for (SseEmitter emitter : targets) {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // 客户端已断开，无需处理
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        heartbeatExecutor.shutdownNow();
        emitters.values().forEach(set -> set.forEach(SseEmitter::complete));
        emitters.clear();
        buffers.clear();
    }

    private void register(String sessionId, SseEmitter emitter) {
        emitters.computeIfAbsent(sessionId, key -> ConcurrentHashMap.newKeySet()).add(emitter);
    }

    private void unregister(String sessionId, SseEmitter emitter) {
        Set<SseEmitter> set = emitters.get(sessionId);
        if (set != null) {
            set.remove(emitter);
            if (set.isEmpty()) {
                emitters.remove(sessionId, set);
            }
        }
    }

    private boolean send(SseEmitter emitter, AgentXEventRecord record) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("seq", record.seq());
        body.put("turnId", record.turnId());
        body.put("payload", readPayload(record.payloadJson()));
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event().name(record.type());
            if (record.seq() != null) {
                builder.id(String.valueOf(record.seq()));
            }
            builder.data(body, MediaType.APPLICATION_JSON);
            emitter.send(builder);
            return true;
        } catch (IOException | IllegalStateException e) {
            log.debug("AgentX SSE 推送失败，移除订阅: sessionId={}, type={}, reason={}",
                    record.sessionId(), record.type(), e.getMessage());
            return false;
        }
    }

    private Object readPayload(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    private void heartbeat() {
        Map<String, Object> payload = Map.of("ts", System.currentTimeMillis());
        for (Map.Entry<String, Set<SseEmitter>> entry : emitters.entrySet()) {
            String json;
            try {
                json = objectMapper.writeValueAsString(payload);
            } catch (Exception e) {
                continue;
            }
            AgentXEventRecord record = new AgentXEventRecord(null, entry.getKey(), null,
                    AgentXEventType.HEARTBEAT, json, java.time.LocalDateTime.now());
            for (SseEmitter emitter : entry.getValue()) {
                if (!send(emitter, record)) {
                    unregister(entry.getKey(), emitter);
                }
            }
        }
    }
}
