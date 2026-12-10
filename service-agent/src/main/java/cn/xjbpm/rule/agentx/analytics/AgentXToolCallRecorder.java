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
package cn.xjbpm.rule.agentx.analytics;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.AgentXToolCallRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXToolCallEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 工具调用埋点：把事件桥上的工具生命周期落成一条事实表记录。
 * <p>
 * 起始时间放在进程级 Map 而不是运行上下文，因为 HITL 审批恢复会重建上下文；
 * 同一逻辑调用的 key 跨恢复稳定，{@code total_ms} 因此包含审批等待。<br>
 * 统计链路永远不能影响对话：所有入口吞异常，总开关关闭时直接跳过。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXToolCallRecorder {

    private static final int MAX_PENDING = 2000;

    private static final int MAX_SESSION_CACHE = 5000;

    private static final long STALE_MS = 30L * 60 * 1000;

    private static final int MAX_ERROR_MESSAGE = 1000;

    /** 失败原因码前缀，工具基类统一返回形如 {@code TOOL_ERROR: message} 的文本 */
    private static final Pattern ERROR_CODE_PREFIX = Pattern.compile("^\\s*([A-Z][A-Z0-9_]{1,63}):");

    static final String CODE_UNKNOWN = "UNKNOWN";

    static final String CODE_DENIED = "USER_DENIED";

    static final String CODE_INTERRUPTED = "INTERRUPTED";

    private final AgentXToolCallRepository repository;

    private final AgentXSessionRepository sessionRepository;

    private final AgentXProperties properties;

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    private final Map<String, SessionMeta> sessionMeta = new ConcurrentHashMap<>();

    public void onCallStart(String sessionId, String turnId, String toolCallId, String toolName,
                            String source) {
        if (!enabled()) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            pending.computeIfAbsent(key(turnId, source, toolCallId), k -> new Pending(now));
            if (pending.size() > MAX_PENDING) {
                evictStale(now);
            }
        } catch (Exception e) {
            log.warn("记录工具调用起点失败: {}", e.getMessage());
        }
    }

    public void onResultStart(String sessionId, String turnId, String toolCallId, String toolName,
                              String source) {
        if (!enabled()) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            pending.computeIfAbsent(key(turnId, source, toolCallId), k -> new Pending(now))
                    .execStartMs = now;
        } catch (Exception e) {
            log.warn("记录工具执行起点失败: {}", e.getMessage());
        }
    }

    public void onResultEnd(String sessionId, String turnId, String toolCallId, String toolName,
                            String source, String state, int argsChars, int resultChars,
                            String resultText) {
        if (!enabled()) {
            return;
        }
        try {
            if (sessionId == null || turnId == null || toolCallId == null) {
                return;
            }
            long now = System.currentTimeMillis();
            Pending start = pending.remove(key(turnId, source, toolCallId));
            long callStart = start == null ? now : start.callStartMs;
            Long execStart = start == null ? null : start.execStartMs;

            AgentXToolCallEntity entity = new AgentXToolCallEntity();
            entity.setSessionId(sessionId);
            entity.setTurnId(turnId);
            entity.setToolCallId(toolCallId);
            entity.setSource(source);
            entity.setToolName(toolName);
            entity.setState(state);
            entity.setExecMs(execStart == null ? null : elapsed(execStart, now));
            entity.setTotalMs(Math.max(0L, now - callStart));
            entity.setArgsChars(argsChars);
            entity.setResultChars(resultChars);
            if (!AgentXToolCallEntity.STATE_SUCCESS.equals(state)) {
                entity.setErrorCode(errorCode(state, resultText));
                entity.setErrorMessage(errorMessage(resultText));
            }
            entity.setStartedAt(toLocal(callStart));
            entity.setFinishedAt(toLocal(now));

            SessionMeta meta = meta(sessionId);
            entity.setOwnerId(meta.ownerId());
            entity.setMainAgentId(meta.mainAgentId());

            repository.save(entity);
        } catch (DataIntegrityViolationException e) {
            // 审批恢复或重放会重复结束同一调用，唯一键冲突视为已记录
            log.debug("工具调用记录重复，已忽略: {}", e.getMessage());
        } catch (Exception e) {
            log.warn("记录工具调用指标失败: {}", e.getMessage());
        }
    }

    private SessionMeta meta(String sessionId) {
        if (sessionMeta.size() > MAX_SESSION_CACHE) {
            sessionMeta.clear();
        }
        return sessionMeta.computeIfAbsent(sessionId, id -> {
            AgentXSessionEntity session = sessionRepository.findById(id).orElse(null);
            if (session == null) {
                return new SessionMeta(null, null);
            }
            return new SessionMeta(session.getOwnerId(), session.getMainAgentId());
        });
    }

    private void evictStale(long now) {
        pending.entrySet().removeIf(entry -> now - entry.getValue().callStartMs > STALE_MS);
    }

    private boolean enabled() {
        return properties.getAnalytics().isEnabled();
    }

    private static String key(String turnId, String source, String toolCallId) {
        return String.valueOf(turnId) + '\0' + String.valueOf(source) + '\0' + String.valueOf(toolCallId);
    }

    /** 原因码：优先取工具返回文本的错误码前缀；审批拒绝/中断没有前缀，按状态归类。 */
    static String errorCode(String state, String resultText) {
        if (AgentXToolCallEntity.STATE_DENIED.equals(state)) {
            return CODE_DENIED;
        }
        if ("INTERRUPTED".equals(state)) {
            return CODE_INTERRUPTED;
        }
        if (resultText != null) {
            Matcher matcher = ERROR_CODE_PREFIX.matcher(resultText);
            if (matcher.find()) {
                return matcher.group(1);
            }
        }
        return CODE_UNKNOWN;
    }

    private static String errorMessage(String resultText) {
        if (resultText == null || resultText.isBlank()) {
            return null;
        }
        String text = resultText.trim();
        return text.length() > MAX_ERROR_MESSAGE ? text.substring(0, MAX_ERROR_MESSAGE) + "…" : text;
    }

    private static Integer elapsed(long from, long to) {
        long millis = Math.max(0L, to - from);
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }

    private static LocalDateTime toLocal(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
    }

    private static final class Pending {

        private final long callStartMs;

        private volatile Long execStartMs;

        private Pending(long callStartMs) {
            this.callStartMs = callStartMs;
        }
    }

    private record SessionMeta(String ownerId, Long mainAgentId) {
    }
}
