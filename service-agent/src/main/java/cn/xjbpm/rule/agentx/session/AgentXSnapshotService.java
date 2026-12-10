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

import cn.xjbpm.rule.agentx.analytics.AgentXDispatchRecorder;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventStore;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXTurnBuffer;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXMessageEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AgentXTurnEntity;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 断线重连快照：会话 + 最近轮次/消息 + 事件游标 + 当前块正文。
 * <p>
 * 前端拿到 {@code lastSeq} 后以 {@code after=lastSeq} 重连；当前块正文由内存 buffer 补齐，
 * 进程重启后未 checkpoint 的段落会缺失，对应轮次已标记 INTERRUPTED。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXSnapshotService {

    private final AgentXSessionRepository sessionRepository;
    private final AgentXSessionService sessionService;
    private final AgentXTurnService turnService;
    private final AgentXMessageService messageService;
    private final AgentXEventStore eventStore;
    private final AgentXStreamRegistry streamRegistry;
    private final AgentXProperties properties;
    private final ObjectMapper objectMapper;
    private final AgentXDispatchRecorder dispatchRecorder;

    public AgentXChatVO.Snapshot snapshot(String sessionId) {
        AgentXSessionEntity session = sessionRepository.findById(sessionId).orElse(null);
        if (session == null) {
            return new AgentXChatVO.Snapshot();
        }
        AgentXChatVO.Snapshot view = new AgentXChatVO.Snapshot();
        view.setSession(sessionView(session));
        view.setTurns(turnService.listBySession(sessionId).stream().map(this::turnView).toList());
        view.setMessages(messageService.recent(sessionId, properties.getSnapshotMessages())
                .stream().map(this::messageView).toList());
        view.setEvents(eventStore.recent(sessionId, properties.getReplayLimit())
                .stream().map(this::eventView).toList());
        view.setLastSeq(eventStore.lastSeq(sessionId));
        turnService.currentRunning(sessionId).ifPresent(turn -> {
            AgentXTurnBuffer buffer = streamRegistry.findBuffer(turn.getTurnId());
            AgentXChatVO.SnapshotRunning running = new AgentXChatVO.SnapshotRunning();
            running.setTurnId(turn.getTurnId());
            running.setText(buffer == null ? "" : buffer.text());
            running.setThinking(buffer == null ? "" : buffer.thinking());
            view.setRunning(running);
        });
        return view;
    }

    private AgentXChatVO.SnapshotSession sessionView(AgentXSessionEntity session) {
        AgentXChatVO.SnapshotSession view = new AgentXChatVO.SnapshotSession();
        view.setSessionId(session.getSessionId());
        view.setTitle(session.getTitle());
        view.setModel(session.getModel());
        view.setProviderId(session.getProviderId());
        view.setMainAgentId(session.getMainAgentId());
        view.setStatus(session.getStatus());
        view.setPlanMode(Boolean.TRUE.equals(session.getPlanMode()));
        AgentXPermissionPolicy policy = AgentXPermissionPolicy.resolve(null,
                session.getPermissionMode(), session.getPermissionToolsJson());
        view.setPermissionMode(policy.mode().name());
        view.setPermissionTools(policy.approvalTools());
        view.setTodos(readJson(session.getTodosJson()));
        view.setUpdateTime(session.getUpdateTime());
        return view;
    }

    private AgentXChatVO.SnapshotTurn turnView(AgentXTurnEntity turn) {
        AgentXChatVO.SnapshotTurn view = new AgentXChatVO.SnapshotTurn();
        view.setTurnId(turn.getTurnId());
        view.setStatus(turn.getStatus());
        view.setModel(turn.getModel());
        view.setTokensIn(turn.getTokensIn());
        view.setTokensOut(turn.getTokensOut());
        view.setErrorCode(turn.getErrorCode());
        view.setErrorMessage(turn.getErrorMessage());
        view.setCreateTime(turn.getCreateTime());
        view.setFinishedAt(turn.getFinishedAt());
        return view;
    }

    private AgentXChatVO.SnapshotMessage messageView(AgentXMessageEntity message) {
        AgentXChatVO.SnapshotMessage view = new AgentXChatVO.SnapshotMessage();
        view.setId(message.getId());
        view.setTurnId(message.getTurnId());
        view.setRole(message.getRole());
        view.setKind(message.getKind() == null ? AgentXMessageEntity.KIND_CHAT : message.getKind());
        view.setContent(message.getContent());
        view.setBlocks(readJson(message.getBlocksJson()));
        view.setCompressed(Boolean.TRUE.equals(message.getCompressed()));
        view.setCreateTime(message.getCreateTime());
        return view;
    }

    private AgentXChatVO.SnapshotEvent eventView(AgentXEventRecord record) {
        AgentXChatVO.SnapshotEvent view = new AgentXChatVO.SnapshotEvent();
        view.setSeq(record.seq());
        view.setTurnId(record.turnId());
        view.setType(record.type());
        view.setPayload(readJson(record.payloadJson()));
        view.setCreateTime(record.createTime());
        return view;
    }

    private Object readJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return json;
        }
    }

    /** 启动恢复：遗留 RUNNING 轮次标记 INTERRUPTED，遗留 RUNNING 会话复位 IDLE；挂起轮次保持可应答。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!properties.isMarkInterruptedOnStartup()) {
            return;
        }
        try {
            List<String> interruptedTurnIds = turnService.markRunningAsInterrupted();
            dispatchRecorder.onStartupRecovery(interruptedTurnIds);
            sessionService.markRunningIdle();
        } catch (Exception e) {
            log.warn("AgentX 启动恢复失败（不影响主流程）: {}", e.getMessage(), e);
        }
    }
}
