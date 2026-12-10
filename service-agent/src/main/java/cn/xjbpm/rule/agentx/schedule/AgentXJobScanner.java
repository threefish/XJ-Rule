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
package cn.xjbpm.rule.agentx.schedule;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.service.tool.ProbeCondition;
import cn.xjbpm.rule.service.tool.ProbeConditionValidator;
import cn.xjbpm.rule.service.tool.ToolExecutionContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 等待/定时作业扫描器。
 * <p>
 * 统一用条件抢占，多实例下同一作业只有一个执行者。等待探测在无登录线程上重建归属身份，
 * 只允许只读、非外部的工具；定时到点开新轮次，会话忙则顺延。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXJobScanner {

    private final AgentXProperties properties;
    private final AgentXScheduleService scheduleService;
    private final AgentXChatService chatService;
    private final AgentXToolkitFactory toolkitFactory;
    private final AgentXSessionService sessionService;
    private final SysUserService sysUserService;
    private final ObjectMapper objectMapper;
    private final String workerId = "agentx-" + UUID.randomUUID().toString().substring(0, 8);
    private final AtomicBoolean scanningWaits = new AtomicBoolean(false);
    private final AtomicBoolean scanningSchedules = new AtomicBoolean(false);

    @Scheduled(fixedDelayString = "${rule.agentx.job-scan-interval-ms:5000}",
            initialDelayString = "${rule.agentx.job-scan-initial-delay-ms:20000}")
    public void scan() {
        if (!properties.isEnabled()) {
            return;
        }
        scanWaits();
        scanSchedules();
    }

    /** 启动即回收崩溃时残留的抢占作业，不等第一轮定时扫描。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverStaleJobs() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            scheduleService.requeueStaleJobs();
        } catch (Exception e) {
            log.warn("AgentX 作业启动恢复失败（不影响主流程）: {}", e.getMessage(), e);
        }
    }

    @Scheduled(fixedDelay = 3_600_000L, initialDelay = 300_000L)
    public void purge() {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            scheduleService.purgeFinished(properties.getJobRetentionDays());
        } catch (Exception e) {
            log.error("定时清理等待/定时作业失败", e);
        }
    }

    private void scanWaits() {
        if (!scanningWaits.compareAndSet(false, true)) {
            return;
        }
        try {
            for (String jobId : scheduleService.findDueWaitIds(LocalDateTime.now())) {
                Optional<AgentXJobEntity> claimed = scheduleService.claimWait(jobId, workerId);
                if (claimed.isEmpty()) {
                    continue;
                }
                try {
                    processWait(claimed.get());
                } catch (Exception e) {
                    log.error("等待作业处理失败: jobId={}", jobId, e);
                    scheduleService.finishJob(jobId, AgentXJobEntity.STATUS_FAILED,
                            null, rootMessage(e));
                }
            }
        } catch (Exception e) {
            log.error("等待作业扫描失败", e);
        } finally {
            scanningWaits.set(false);
        }
    }

    private void processWait(AgentXJobEntity job) {
        LocalDateTime now = LocalDateTime.now();
        if (job.getDeadlineAt() != null && !now.isBefore(job.getDeadlineAt())) {
            finishAndResume(job, AgentXJobEntity.TAG_DEADLINE, job.getLastProbeResult(), null);
            return;
        }
        int maxProbes = Math.max(1, properties.getJobMaxProbes());
        if (job.getAttempts() != null && job.getAttempts() > maxProbes) {
            finishAndResume(job, AgentXJobEntity.TAG_MAX_PROBES, job.getLastProbeResult(), null);
            return;
        }

        ProbeOutcome outcome = runProbe(job);
        if (outcome.error() != null) {
            int errorCount = (job.getProbeErrorCount() == null ? 0 : job.getProbeErrorCount()) + 1;
            int maxErrors = Math.max(1, properties.getJobMaxProbeErrors());
            if (errorCount >= maxErrors) {
                finishAndResume(job, AgentXJobEntity.TAG_PROBE_ERROR, job.getLastProbeResult(),
                        outcome.error());
                return;
            }
            scheduleService.rescheduleWait(job.getJobId(), intervalOf(job),
                    job.getLastProbeResult(), outcome.error(), errorCount);
            scheduleService.emitWaitProgress(job.getSessionId(), job, "retrying",
                    "探测失败（第 " + errorCount + " 次）：" + outcome.error());
            return;
        }

        String result = outcome.result();
        job.setLastProbeResult(result);
        ProbeCondition.Condition until = readCondition(job.getUntilCondition());
        ProbeCondition.Condition failIf = readCondition(job.getFailCondition());
        if (ProbeCondition.matches(until, result)) {
            finishAndResume(job, AgentXJobEntity.TAG_SATISFIED, result, null);
            return;
        }
        if (failIf != null && ProbeCondition.matches(failIf, result)) {
            finishAndResume(job, AgentXJobEntity.TAG_FAIL_IF, result, null);
            return;
        }
        ProbeConditionValidator.Result invalid = ProbeConditionValidator.validate(until, failIf, result);
        if (!invalid.valid()) {
            finishAndResume(job, AgentXJobEntity.TAG_CONDITION_INVALID, result, invalid.modelHint());
            return;
        }

        scheduleService.rescheduleWait(job.getJobId(), intervalOf(job), result, null, 0);
        scheduleService.emitWaitProgress(job.getSessionId(), job, "waiting", "条件未满足，继续等待");
    }

    /** 结束等待并回到原轮次；恢复失败时至少把终态写进事件流。 */
    private void finishAndResume(AgentXJobEntity job, String tag, String result, String hint) {
        if (result != null) {
            job.setLastProbeResult(result);
        }
        String state = AgentXScheduleService.waitState(tag);
        String message = AgentXScheduleService.waitMessage(tag);
        Map<String, Object> payload = scheduleService.waitPayload(job);
        payload.put("state", state);
        payload.put("message", message);
        scheduleService.finishJob(job.getJobId(), AgentXJobEntity.STATUS_DONE,
                job.getLastProbeResult(), message);
        String text = scheduleService.buildWaitResultText(job, tag, hint);
        boolean resumed = chatService.resumeWaiting(job, text, AgentXEventType.WAIT_PROGRESS, payload);
        if (!resumed) {
            log.warn("等待结束但轮次未恢复: jobId={}, tag={}", job.getJobId(), tag);
            scheduleService.emitWaitProgress(job.getSessionId(), job, state, message);
        }
    }

    private ProbeOutcome runProbe(AgentXJobEntity job) {
        try {
            if (AgentXRepeatTool.NAME.equals(job.getProbeTool())) {
                return ProbeOutcome.failure("重复调用工具不能作为等待探针: " + job.getProbeTool());
            }
            AgentXToolContext context = headlessContext(job.getSessionId(), job.getTurnId(),
                    job.getOwnerId(), job.getSelectionJson(), "agentx-job-" + job.getJobId());
            Toolkit toolkit = toolkitFactory.build(context);
            AgentTool tool = toolkit.getTool(job.getProbeTool());
            if (tool == null) {
                return ProbeOutcome.failure("探测工具本轮不可用: " + job.getProbeTool());
            }
            if (!tool.isReadOnly()) {
                return ProbeOutcome.failure("探测工具不是只读工具: " + job.getProbeTool());
            }
            if (!(tool instanceof ToolBase base) || base.isExternalTool()) {
                return ProbeOutcome.failure("探测工具不支持后台执行: " + job.getProbeTool());
            }
            Map<String, Object> args = readArgs(job.getProbeArgs());
            String callId = "probe-" + job.getJobId();
            ToolCallParam param = ToolCallParam.builder()
                    .toolUseBlock(new ToolUseBlock(callId, job.getProbeTool(), args))
                    .input(args)
                    .build();
            ToolResultBlock block = base.callAsync(param)
                    .block(Duration.ofSeconds(Math.max(5, properties.getJobProbeTimeoutSeconds())));
            if (block == null) {
                return ProbeOutcome.failure("探测超时（无结果）");
            }
            String text = textOf(block);
            if (block.getState() != null && block.getState().name().equals("ERROR")) {
                return ProbeOutcome.failure(text.isBlank() ? "探测返回错误" : text);
            }
            return ProbeOutcome.success(text);
        } catch (Exception e) {
            log.warn("等待探测执行异常: jobId={}, probe={}", job.getJobId(), job.getProbeTool(), e);
            return ProbeOutcome.failure("探测执行异常: " + rootMessage(e));
        }
    }

    private void scanSchedules() {
        if (!scanningSchedules.compareAndSet(false, true)) {
            return;
        }
        try {
            for (String jobId : scheduleService.findDueScheduleIds(LocalDateTime.now())) {
                Optional<AgentXJobEntity> claimed = scheduleService.claimSchedule(jobId, workerId);
                if (claimed.isEmpty()) {
                    continue;
                }
                try {
                    processSchedule(claimed.get());
                } catch (Exception e) {
                    log.error("定时任务处理失败: jobId={}", jobId, e);
                    scheduleService.finishJob(jobId, AgentXJobEntity.STATUS_FAILED, null, rootMessage(e));
                }
            }
        } catch (Exception e) {
            log.error("定时任务扫描失败", e);
        } finally {
            scanningSchedules.set(false);
        }
    }

    private void processSchedule(AgentXJobEntity job) {
        LocalDateTime now = LocalDateTime.now();
        if (job.getDeadlineAt() != null && !now.isBefore(job.getDeadlineAt())) {
            failSchedule(job, "已超过触发窗口，任务未执行");
            return;
        }
        AgentXSessionEntity session;
        try {
            session = sessionService.require(job.getSessionId());
        } catch (Exception e) {
            failSchedule(job, "会话不存在或已删除");
            return;
        }
        if (Boolean.TRUE.equals(session.getDeleted())) {
            failSchedule(job, "会话已删除");
            return;
        }

        String turnId = UUID.randomUUID().toString();
        String task = job.getTaskPrompt() == null || job.getTaskPrompt().isBlank()
                ? "执行此前设定的定时任务" : job.getTaskPrompt();
        // 投影正文只用于 UI 展示（kind=schedule 渲染成系统提示），模型输入见下面的 input
        String display = AgentXScheduleService.summaryOf(job);
        if (display.isBlank()) {
            display = "执行此前设定的定时任务";
        }
        StringBuilder input = new StringBuilder();
        input.append("（系统）现在是 ").append(now).append("，你在执行用户事先设定的定时任务。\n");
        if (job.getReason() != null && !job.getReason().isBlank()) {
            input.append("设定原因：").append(job.getReason()).append("\n");
        }
        input.append("任务：\n").append(task)
                .append("\n请直接开始执行并给出结论；需要用户补充信息时再提问。");

        try {
            AgentXToolContext context = headlessContext(job.getSessionId(), turnId,
                    job.getOwnerId(), job.getSelectionJson(), "agentx-schedule-" + job.getJobId());
            chatService.startScheduledTurn(session, turnId, display, input.toString(), context);
            scheduleService.finishJob(job.getJobId(), AgentXJobEntity.STATUS_DONE, null, null);
            job.setStatus(AgentXJobEntity.STATUS_DONE);
            scheduleService.emitSchedule(job.getSessionId(), turnId, AgentXEventType.SCHEDULE_FIRED,
                    job, "定时任务已触发");
            log.info("定时任务触发: jobId={}, sessionId={}, turnId={}", job.getJobId(),
                    job.getSessionId(), turnId);
        } catch (AgentXException e) {
            if (AgentXException.CODE_BUSY.equals(e.getCode())) {
                scheduleService.deferSchedule(job.getJobId(), 1, "会话正在运行，已顺延");
                log.info("定时任务顺延: jobId={}, sessionId={}", job.getJobId(), job.getSessionId());
                return;
            }
            failSchedule(job, e.getMessage());
        } catch (Exception e) {
            failSchedule(job, rootMessage(e));
        }
    }

    private void failSchedule(AgentXJobEntity job, String message) {
        scheduleService.finishJob(job.getJobId(), AgentXJobEntity.STATUS_FAILED, null, message);
        job.setStatus(AgentXJobEntity.STATUS_FAILED);
        job.setLastError(message);
        scheduleService.emitSchedule(job.getSessionId(), job.getTurnId(), AgentXEventType.SCHEDULE_FIRED,
                job, "定时任务未执行：" + message);
        log.warn("定时任务未执行: jobId={}, reason={}", job.getJobId(), message);
    }

    /** 无登录线程上重建作业归属身份；工具执行时由 ToolExecutionContext 注入并清理。 */
    private AgentXToolContext headlessContext(String sessionId, String turnId, String ownerId,
                                              String selectionJson, String traceId) {
        SysUserService.UserWithRole user = sysUserService.findActiveByUsername(ownerId);
        if (user == null) {
            throw new IllegalStateException("作业归属用户不可用: " + ownerId);
        }
        ToolExecutionContext.Snapshot snapshot = new ToolExecutionContext.Snapshot(
                sessionId,
                new cn.xjbpm.rule.service.UserContext.CurrentUser(user.user().getUsername(),
                        user.roleCode(), user.admin()),
                new LlmBillingSubject(ownerId, LlmUsageSource.AUTOMATION, sessionId, null, null),
                Map.of("traceId", traceId));
        return new AgentXToolContext(sessionId, turnId, readSelection(selectionJson), snapshot);
    }

    private AgentXSelection readSelection(String json) {
        if (json == null || json.isBlank()) {
            return AgentXSelection.empty();
        }
        try {
            return objectMapper.readValue(json, AgentXSelection.class);
        } catch (Exception e) {
            log.warn("AgentX 作业上下文选择解析失败，按默认授权执行: {}", e.getMessage());
            return AgentXSelection.empty();
        }
    }

    private Map<String, Object> readArgs(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            throw new IllegalStateException("作业探测参数损坏: " + e.getMessage());
        }
    }

    private ProbeCondition.Condition readCondition(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return ProbeCondition.parse(objectMapper.readValue(json,
                    new TypeReference<Map<String, Object>>() {
                    }));
        } catch (Exception e) {
            log.warn("等待条件解析失败: {}", e.getMessage());
            return null;
        }
    }

    private int intervalOf(AgentXJobEntity job) {
        int interval = job.getIntervalSeconds() == null ? 10 : job.getIntervalSeconds();
        return Math.max(5, Math.min(60, interval));
    }

    private static String textOf(ToolResultBlock block) {
        StringBuilder sb = new StringBuilder();
        List<ContentBlock> output = block.getOutput();
        if (output != null) {
            for (ContentBlock content : output) {
                if (content instanceof TextBlock text && text.getText() != null) {
                    sb.append(text.getText());
                }
            }
        }
        return sb.toString();
    }

    private static String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    private record ProbeOutcome(String result, String error) {

        static ProbeOutcome success(String result) {
            return new ProbeOutcome(result == null ? "" : result, null);
        }

        static ProbeOutcome failure(String error) {
            return new ProbeOutcome(null, error);
        }
    }
}
