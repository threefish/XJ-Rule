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

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.stream.AgentXStreamRegistry;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * 会话生命周期与归属校验。
 * <p>
 * 所有读写都以 {@code ownerId} 为准做隔离；管理员只能通过显式参数越权查看，工具与
 * 运行链路永远使用登录用户身份。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXSessionService {

    /** 学习窗口的合理区间：下限 1K，上限 4M，避免异常报数把触发阈值带偏。 */
    public static final int MIN_LEARNED_WINDOW = 1_024;
    public static final int MAX_LEARNED_WINDOW = 4_000_000;

    private final AgentXSessionRepository sessionRepository;
    private final AgentXStreamRegistry streamRegistry;

    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity create(String ownerId, String title, String model, Long providerId) {
        return create(ownerId, title, model, providerId, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity create(String ownerId, String title, String model, Long providerId,
                                      Long mainAgentId) {
        LocalDateTime now = LocalDateTime.now();
        AgentXSessionEntity entity = new AgentXSessionEntity();
        entity.setSessionId(UUID.randomUUID().toString());
        entity.setOwnerId(ownerId);
        entity.setTitle(title == null || title.isBlank() ? "新对话" : title.trim());
        entity.setModel(model);
        entity.setProviderId(providerId);
        entity.setMainAgentId(mainAgentId);
        entity.setStatus(AgentXSessionEntity.STATUS_IDLE);
        entity.setPlanMode(false);
        entity.setDeleted(false);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        return sessionRepository.save(entity);
    }

    /**
     * 外部通道按确定性会话 ID 建会话：已存在时对齐模型与权限列，不存在时按给定 ID 新建。
     * <p>
     * 归属不一致直接拒绝：确定性 ID 让同一条 IM 会话只会落在同一个执行账号上，
     * 出现跨归属只可能是数据被手工改写。
     */
    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity ensure(String ownerId, String sessionId, String title, String model,
                                      Long providerId, String permissionMode, String permissionToolsJson) {
        LocalDateTime now = LocalDateTime.now();
        AgentXSessionEntity entity = sessionRepository.findById(sessionId)
                .filter(session -> !Boolean.TRUE.equals(session.getDeleted()))
                .orElse(null);
        if (entity == null) {
            entity = new AgentXSessionEntity();
            entity.setSessionId(sessionId);
            entity.setOwnerId(ownerId);
            entity.setTitle(title == null || title.isBlank() ? "新对话" : title.trim());
            entity.setModel(model);
            entity.setProviderId(providerId);
            entity.setStatus(AgentXSessionEntity.STATUS_IDLE);
            entity.setPlanMode(false);
            entity.setPermissionMode(permissionMode);
            entity.setPermissionToolsJson("SELECTIVE".equals(permissionMode) ? permissionToolsJson : null);
            entity.setDeleted(false);
            entity.setCreateTime(now);
            entity.setUpdateTime(now);
            return sessionRepository.save(entity);
        }
        if (!Objects.equals(ownerId, entity.getOwnerId())) {
            throw new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在");
        }
        boolean changed = false;
        if (model != null && !model.isBlank()
                && (!model.equals(entity.getModel()) || !Objects.equals(providerId, entity.getProviderId()))) {
            entity.setModel(model);
            entity.setProviderId(providerId);
            // 窗口学习值跟模型绑定：换模型即失效，按新模型配置重新学习
            entity.setLearnedContextWindow(null);
            changed = true;
        }
        if (permissionMode != null && !permissionMode.equals(entity.getPermissionMode())) {
            entity.setPermissionMode(permissionMode);
            changed = true;
        }
        String tools = "SELECTIVE".equals(permissionMode) ? permissionToolsJson : null;
        if (permissionMode != null && !Objects.equals(tools, entity.getPermissionToolsJson())) {
            entity.setPermissionToolsJson(tools);
            changed = true;
        }
        if (!changed) {
            return entity;
        }
        entity.setUpdateTime(now);
        return sessionRepository.save(entity);
    }

    public Page<AgentXSessionEntity> page(String ownerId, boolean admin, Pageable pageable) {
        return admin
                ? sessionRepository.findByDeletedFalseOrderByUpdateTimeDesc(pageable)
                : sessionRepository.findByOwnerIdAndDeletedFalseOrderByUpdateTimeDesc(ownerId, pageable);
    }

    /** 取会话并校验归属；不存在与无权访问统一按「不存在」处理，避免探测。 */
    public AgentXSessionEntity getOwned(String sessionId, String ownerId, boolean admin) {
        AgentXSessionEntity entity = sessionRepository.findById(sessionId)
                .filter(session -> !Boolean.TRUE.equals(session.getDeleted()))
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在"));
        if (!admin && !entity.getOwnerId().equals(ownerId)) {
            throw new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在");
        }
        return entity;
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity rename(String sessionId, String ownerId, boolean admin, String title) {
        AgentXSessionEntity entity = getOwned(sessionId, ownerId, admin);
        entity.setTitle(title == null || title.isBlank() ? entity.getTitle() : title.trim());
        entity.setUpdateTime(LocalDateTime.now());
        return sessionRepository.save(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity updateModel(String sessionId, String model, Long providerId) {
        AgentXSessionEntity entity = require(sessionId);
        boolean switched = !Objects.equals(model, entity.getModel())
                || !Objects.equals(providerId, entity.getProviderId());
        entity.setModel(model);
        entity.setProviderId(providerId);
        if (switched) {
            // 窗口学习值跟模型绑定：换模型即失效，按新模型配置重新学习
            entity.setLearnedContextWindow(null);
        }
        entity.setUpdateTime(LocalDateTime.now());
        return sessionRepository.save(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity updatePlanMode(String sessionId, boolean planMode) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setPlanMode(planMode);
        entity.setUpdateTime(LocalDateTime.now());
        return sessionRepository.save(entity);
    }

    /** 切换会话使用的主智能体；下一轮构建 Agent 时生效。 */
    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity updateMainAgent(String sessionId, Long mainAgentId) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setMainAgentId(mainAgentId);
        entity.setUpdateTime(LocalDateTime.now());
        return sessionRepository.save(entity);
    }

    /**
     * 更新会话权限策略。
     * <p>
     * {@code toolsJson} 为 null 表示默认全部写工具，{@code "[]"} 表示仅 DDL；
     * FULL/AUTO 模式不保留旧的选择列表，统一清空。
     */
    @Transactional(rollbackFor = Exception.class)
    public AgentXSessionEntity updatePermission(String sessionId, String permissionMode, String toolsJson) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setPermissionMode(permissionMode);
        entity.setPermissionToolsJson("SELECTIVE".equals(permissionMode) ? toolsJson : null);
        entity.setUpdateTime(LocalDateTime.now());
        return sessionRepository.save(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateTodos(String sessionId, String todosJson) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setTodosJson(todosJson);
        entity.setUpdateTime(LocalDateTime.now());
        sessionRepository.save(entity);
    }

    /**
     * 用一次真实 prompt_tokens 校准本地估算系数。
     * <p>
     * 只在小偏差时才更新（2% 以内不动，避免抖动）；系数按 0.5 权重平滑并夹在 1~3，
     * 单次异常请求不会把触发阈值带跑偏。
     *
     * @return 更新后的系数；估算值无效时返回 null 表示未更新
     */
    @Transactional(rollbackFor = Exception.class)
    public Double calibrateContext(String sessionId, long realPromptTokens, long localEstimate) {
        if (realPromptTokens <= 0 || localEstimate <= 0) {
            return null;
        }
        AgentXSessionEntity entity = require(sessionId);
        double observed = Math.max(1.0, Math.min(3.0, (double) realPromptTokens / localEstimate));
        Double previous = entity.getContextCalibration();
        double next = previous == null ? observed : previous * 0.5 + observed * 0.5;
        next = Math.round(next * 1000d) / 1000d;
        if (previous != null && Math.abs(previous - next) < 0.02 * previous) {
            return previous;
        }
        entity.setContextCalibration(next);
        sessionRepository.save(entity);
        return next;
    }

    /**
     * 记录会话级有效窗口学习值。
     * <p>
     * 成功调用的真实用量只能证明窗口不小于该用量，真实超限则证明窗口更小；
     * 调用方负责决定升降，这里只做区间收敛与去重写库。
     *
     * @return 是否发生更新
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean saveLearnedWindow(String sessionId, int window) {
        if (window <= 0) {
            return false;
        }
        int clamped = Math.max(MIN_LEARNED_WINDOW, Math.min(MAX_LEARNED_WINDOW, window));
        AgentXSessionEntity entity = require(sessionId);
        if (Objects.equals(entity.getLearnedContextWindow(), clamped)) {
            return false;
        }
        entity.setLearnedContextWindow(clamped);
        entity.setUpdateTime(LocalDateTime.now());
        sessionRepository.save(entity);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(String sessionId, String status) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setStatus(status);
        entity.setUpdateTime(LocalDateTime.now());
        sessionRepository.save(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public void touch(String sessionId) {
        AgentXSessionEntity entity = require(sessionId);
        entity.setUpdateTime(LocalDateTime.now());
        sessionRepository.save(entity);
    }

    /** 进程重启后把遗留 RUNNING 会话复位为空闲，避免列表长期显示「运行中」。 */
    @Transactional(rollbackFor = Exception.class)
    public int markRunningIdle() {
        int updated = sessionRepository.markRunningAsIdle();
        if (updated > 0) {
            log.warn("AgentX 启动恢复: 会话复位, count={}", updated);
        }
        return updated;
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(String sessionId, String ownerId, boolean admin) {
        AgentXSessionEntity entity = getOwned(sessionId, ownerId, admin);
        entity.setDeleted(true);
        entity.setUpdateTime(LocalDateTime.now());
        sessionRepository.save(entity);
        streamRegistry.closeSession(sessionId);
    }

    public AgentXSessionEntity require(String sessionId) {
        return sessionRepository.findById(sessionId)
                .filter(session -> !Boolean.TRUE.equals(session.getDeleted()))
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在"));
    }
}
