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
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.repository.AgentXJobRepository;
import cn.xjbpm.rule.repository.AgentXSessionRepository;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.tool.ProbeCondition;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 等待/定时作业的生命周期。
 * <p>
 * 写入口只有两个：{@code wait_for} 挂起前登记 WAIT，{@code schedule_task} 登记 SCHEDULE。
 * 扫描器用条件更新抢占，探测与恢复都由 {@link AgentXJobScanner} 驱动；作业自带归属、模型与
 * 轮次，重启后不依赖内存状态。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class AgentXScheduleService {

    private static final int MAX_RESULT_CHARS = 8 * 1024;
    private static final int MAX_SUMMARY_CHARS = 60;
    private static final String SUMMARY_BREAKS = "\n：:。；;！!？?，,、";
    private static final Object CREATE_LOCK = new Object();

    private final AgentXJobRepository jobRepository;
    private final AgentXSessionRepository sessionRepository;
    private final AgentXProperties properties;
    private final AgentXEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final AgentXChatService chatService;

    public AgentXScheduleService(AgentXJobRepository jobRepository,
                                 AgentXSessionRepository sessionRepository,
                                 AgentXProperties properties,
                                 AgentXEventPublisher eventPublisher,
                                 ObjectMapper objectMapper,
                                 @Lazy AgentXChatService chatService) {
        this.jobRepository = jobRepository;
        this.sessionRepository = sessionRepository;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.chatService = chatService;
    }

    // ---- 创建与查询 ----

    /** wait_for 的解析结果，由工具层完成参数校验后传入。 */
    public record WaitSpec(String probeTool, Map<String, Object> probeArgs, ProbeCondition.Condition until,
                           ProbeCondition.Condition failIf, int intervalSeconds, int maxWaitSeconds,
                           String reason) {
    }

    /**
     * 登记等待作业；同一轮次或同一会话只允许一个活动等待。
     */
    @Transactional(rollbackFor = Exception.class)
    public AgentXJobEntity createWait(AgentXToolContext context, WaitSpec spec, String toolCallId) {
        synchronized (CREATE_LOCK) {
            Optional<AgentXJobEntity> duplicate = jobRepository.findFirstByToolCallIdOrderByCreateTimeDesc(toolCallId);
            if (duplicate.isPresent()) {
                return duplicate.get();
            }
            if (jobRepository.findFirstBySessionIdAndKindAndStatusOrderByCreateTimeDesc(
                    context.sessionId(), AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING).isPresent()) {
                throw new IllegalStateException("本会话已有等待中的任务，不能同时发起第二个等待");
            }
            AgentXSessionEntity session = requireSession(context.sessionId());
            LocalDateTime now = LocalDateTime.now();
            AgentXJobEntity job = new AgentXJobEntity();
            job.setJobId(java.util.UUID.randomUUID().toString());
            job.setSessionId(session.getSessionId());
            job.setOwnerId(ownerOf(context));
            job.setModel(session.getModel());
            job.setProviderId(session.getProviderId());
            job.setTurnId(context.turnId());
            job.setKind(AgentXJobEntity.KIND_WAIT);
            job.setStatus(AgentXJobEntity.STATUS_WAITING);
            job.setToolCallId(toolCallId);
            job.setToolName(ToolNames.WAIT_FOR);
            job.setProbeTool(spec.probeTool());
            job.setProbeArgs(writeJson(spec.probeArgs()));
            job.setUntilCondition(writeJson(conditionMap(spec.until())));
            job.setFailCondition(spec.failIf() == null ? null : writeJson(conditionMap(spec.failIf())));
            job.setIntervalSeconds(spec.intervalSeconds());
            job.setNextCheckAt(now.plusSeconds(Math.max(1, spec.intervalSeconds())));
            job.setDeadlineAt(now.plusSeconds(Math.max(spec.intervalSeconds(), spec.maxWaitSeconds())));
            job.setAttempts(0);
            job.setProbeErrorCount(0);
            job.setReason(truncate(spec.reason(), 500));
            job.setSelectionJson(writeSelection(context));
            job.setCreateTime(now);
            job.setUpdateTime(now);
            jobRepository.save(job);
            log.info("登记等待作业: jobId={}, sessionId={}, turnId={}, probe={}, interval={}s, deadline={}",
                    job.getJobId(), job.getSessionId(), job.getTurnId(), job.getProbeTool(),
                    job.getIntervalSeconds(), job.getDeadlineAt());
            return job;
        }
    }

    /**
     * 登记一次性定时任务；不占用会话活动槽，与等待可并存。
     */
    @Transactional(rollbackFor = Exception.class)
    public AgentXJobEntity createSchedule(AgentXToolContext context, LocalDateTime scheduledAt,
                                          String taskPrompt, String summary, String reason) {
        synchronized (CREATE_LOCK) {
            long pending = jobRepository.countBySessionIdAndKindAndStatus(
                    context.sessionId(), AgentXJobEntity.KIND_SCHEDULE, AgentXJobEntity.STATUS_SCHEDULED);
            int max = Math.max(1, properties.getJobMaxSchedulesPerSession());
            if (pending >= max) {
                throw new IllegalStateException("本会话待触发的定时任务已达上限（" + max + " 个），请先取消不需要的任务");
            }
            AgentXSessionEntity session = requireSession(context.sessionId());
            LocalDateTime now = LocalDateTime.now();
            AgentXJobEntity job = new AgentXJobEntity();
            job.setJobId(java.util.UUID.randomUUID().toString());
            job.setSessionId(session.getSessionId());
            job.setOwnerId(ownerOf(context));
            job.setModel(session.getModel());
            job.setProviderId(session.getProviderId());
            job.setTurnId(context.turnId());
            job.setKind(AgentXJobEntity.KIND_SCHEDULE);
            job.setStatus(AgentXJobEntity.STATUS_SCHEDULED);
            job.setProbeArgs("{}");
            job.setProbeTool("");
            job.setIntervalSeconds(0);
            job.setNextCheckAt(scheduledAt);
            job.setScheduleAt(scheduledAt);
            job.setDeadlineAt(scheduledAt.plusMinutes(Math.max(1, properties.getJobScheduleResumeWindowMinutes())));
            job.setAttempts(0);
            job.setProbeErrorCount(0);
            job.setReason(truncate(reason, 500));
            job.setTaskPrompt(truncate(taskPrompt, 4000));
            job.setSummary(summary == null || summary.isBlank()
                    ? deriveSummary(taskPrompt) : clip(summary, 200));
            job.setSelectionJson(writeSelection(context));
            job.setCreateTime(now);
            job.setUpdateTime(now);
            jobRepository.save(job);
            log.info("登记定时任务: jobId={}, sessionId={}, scheduleAt={}, pending={}",
                    job.getJobId(), job.getSessionId(), scheduledAt, pending + 1);
            emitSchedule(context.sessionId(), job.getTurnId(), AgentXEventType.SCHEDULE_CREATED, job, "已设定");
            return job;
        }
    }

    public List<AgentXJobEntity> listSchedules(String sessionId) {
        return jobRepository.findBySessionIdAndKindAndStatusOrderByNextCheckAtAsc(
                sessionId, AgentXJobEntity.KIND_SCHEDULE, AgentXJobEntity.STATUS_SCHEDULED);
    }

    public List<AgentXJobEntity> listBySession(String sessionId) {
        return jobRepository.findBySessionIdOrderByCreateTimeDesc(sessionId);
    }

    public Optional<AgentXJobEntity> find(String jobId) {
        return jobId == null || jobId.isBlank() ? Optional.empty() : jobRepository.findById(jobId);
    }

    public Optional<AgentXJobEntity> findActiveWait(String sessionId, String turnId) {
        return jobRepository.findFirstBySessionIdAndTurnIdAndKindAndStatus(
                sessionId, turnId, AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING);
    }

    public Optional<AgentXJobEntity> findByToolCallId(String toolCallId) {
        if (toolCallId == null || toolCallId.isBlank()) {
            return Optional.empty();
        }
        return jobRepository.findFirstByToolCallIdOrderByCreateTimeDesc(toolCallId);
    }

    // ---- 取消 ----

    /** 取消待触发的定时任务；等待作业由「停止」驱动，不走这里。 */
    @Transactional(rollbackFor = Exception.class)
    public AgentXJobEntity cancelSchedule(String jobId, String sessionId, String reason) {
        AgentXJobEntity job = jobRepository.findById(jobId)
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "任务不存在"));
        if (!sessionId.equals(job.getSessionId())) {
            throw new AgentXException(AgentXException.CODE_NOT_FOUND, "任务不存在");
        }
        if (!AgentXJobEntity.KIND_SCHEDULE.equals(job.getKind())) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "等待任务不能用定时接口取消");
        }
        int updated = jobRepository.cancel(jobId, sessionId,
                List.of(AgentXJobEntity.STATUS_SCHEDULED, AgentXJobEntity.STATUS_RESUMING),
                AgentXJobEntity.STATUS_CANCELLED, truncate(reason, 2000), LocalDateTime.now());
        if (updated == 0) {
            throw new AgentXException(AgentXException.CODE_INVALID_STATE, "任务已结束，无需取消");
        }
        AgentXJobEntity cancelled = jobRepository.findById(jobId).orElse(job);
        emitSchedule(sessionId, job.getTurnId(), AgentXEventType.SCHEDULE_CANCELLED,
                cancelled, "已取消：" + reason);
        log.info("取消定时任务: jobId={}, sessionId={}, reason={}", jobId, sessionId, reason);
        return cancelled;
    }

    /**
     * 用户对挂起轮次点「停止」：取消等待作业并用取消结果恢复同一轮次。
     *
     * @return true 表示这是等待中的回合且已按取消处理
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelActiveWait(String sessionId, String turnId, String reason) {
        Optional<AgentXJobEntity> active = findActiveWait(sessionId, turnId);
        if (active.isEmpty()) {
            return false;
        }
        AgentXJobEntity job = active.get();
        int updated = jobRepository.cancel(job.getJobId(), sessionId,
                List.of(AgentXJobEntity.STATUS_WAITING, AgentXJobEntity.STATUS_RESUMING),
                AgentXJobEntity.STATUS_CANCELLED, truncate(reason, 2000), LocalDateTime.now());
        if (updated == 0) {
            return false;
        }
        Map<String, Object> payload = waitPayload(job);
        payload.put("state", "cancelled");
        payload.put("message", reason);
        boolean resumed = chatService.resumeWaiting(job,
                buildWaitResultText(job, AgentXJobEntity.TAG_CANCELLED), AgentXEventType.WAIT_PROGRESS, payload);
        if (!resumed) {
            log.warn("取消等待时轮次已不在挂起状态: jobId={}, turnId={}", job.getJobId(), turnId);
        }
        return true;
    }

    // ---- 扫描器专用：抢占、重排、收尾 ----

    public List<String> findDueWaitIds(LocalDateTime now) {
        return jobRepository.findDueIds(AgentXJobEntity.KIND_WAIT, AgentXJobEntity.STATUS_WAITING,
                now, PageRequest.of(0, 20));
    }

    public List<String> findDueScheduleIds(LocalDateTime now) {
        return jobRepository.findDueIds(AgentXJobEntity.KIND_SCHEDULE, AgentXJobEntity.STATUS_SCHEDULED,
                now, PageRequest.of(0, 20));
    }

    @Transactional(rollbackFor = Exception.class)
    public Optional<AgentXJobEntity> claimWait(String jobId, String workerId) {
        LocalDateTime now = LocalDateTime.now();
        int claimed = jobRepository.claim(jobId, AgentXJobEntity.STATUS_WAITING, AgentXJobEntity.STATUS_RESUMING,
                workerId, now.plusSeconds(Math.max(30, properties.getJobProbeLeaseSeconds())), now);
        return claimed == 1 ? jobRepository.findById(jobId) : Optional.empty();
    }

    @Transactional(rollbackFor = Exception.class)
    public Optional<AgentXJobEntity> claimSchedule(String jobId, String workerId) {
        LocalDateTime now = LocalDateTime.now();
        int claimed = jobRepository.claim(jobId, AgentXJobEntity.STATUS_SCHEDULED, AgentXJobEntity.STATUS_RESUMING,
                workerId, now.plusMinutes(5), now);
        return claimed == 1 ? jobRepository.findById(jobId) : Optional.empty();
    }

    @Transactional(rollbackFor = Exception.class)
    public void rescheduleWait(String jobId, int intervalSeconds, String probeResult, String error, int errorCount) {
        jobRepository.reschedule(jobId, AgentXJobEntity.STATUS_RESUMING, AgentXJobEntity.STATUS_WAITING,
                LocalDateTime.now().plusSeconds(Math.max(1, intervalSeconds)),
                truncate(probeResult, MAX_RESULT_CHARS), truncate(error, 2000), errorCount, LocalDateTime.now());
    }

    @Transactional(rollbackFor = Exception.class)
    public void deferSchedule(String jobId, int delayMinutes, String error) {
        jobRepository.defer(jobId, AgentXJobEntity.STATUS_RESUMING, AgentXJobEntity.STATUS_SCHEDULED,
                LocalDateTime.now().plusMinutes(Math.max(1, delayMinutes)),
                truncate(error, 2000), LocalDateTime.now());
    }

    @Transactional(rollbackFor = Exception.class)
    public void finishJob(String jobId, String status, String probeResult, String error) {
        jobRepository.finish(jobId,
                List.of(AgentXJobEntity.STATUS_WAITING, AgentXJobEntity.STATUS_RESUMING,
                        AgentXJobEntity.STATUS_SCHEDULED),
                status, truncate(probeResult, MAX_RESULT_CHARS), truncate(error, 2000), LocalDateTime.now());
    }

    @Transactional(rollbackFor = Exception.class)
    public long purgeFinished(int retentionDays) {
        long deleted = jobRepository.deleteByFinishedAtBefore(
                LocalDateTime.now().minusDays(Math.max(1, retentionDays)));
        if (deleted > 0) {
            log.info("清理已结束等待/定时作业: count={}", deleted);
        }
        return deleted;
    }

    /**
     * 启动恢复：崩溃时已抢占但未收尾的作业按租约过期放回原队列。
     * <p>
     * 定时任务为 at-least-once：若崩溃发生在「已开轮次、未写完成态」之间，重启后可能再次触发，
     * 由扫描器按截止时间兜底。
     */
    @Transactional(rollbackFor = Exception.class)
    public int requeueStaleJobs() {
        LocalDateTime now = LocalDateTime.now();
        int waits = jobRepository.requeueStale(AgentXJobEntity.KIND_WAIT,
                AgentXJobEntity.STATUS_RESUMING, AgentXJobEntity.STATUS_WAITING, now);
        int schedules = jobRepository.requeueStale(AgentXJobEntity.KIND_SCHEDULE,
                AgentXJobEntity.STATUS_RESUMING, AgentXJobEntity.STATUS_SCHEDULED, now);
        if (waits + schedules > 0) {
            log.warn("AgentX 启动恢复: 重新排队中断的作业 wait={}, schedule={}", waits, schedules);
        }
        return waits + schedules;
    }

    // ---- 卡片与事件载荷 ----

    /** 面向模型的等待结果说明；恢复后模型据此继续原任务。 */
    public String buildWaitResultText(AgentXJobEntity job, String tag) {
        return buildWaitResultText(job, tag, null);
    }

    /** hint 用于补充条件无效时可选的真实路径，帮助模型一次改写成功。 */
    public String buildWaitResultText(AgentXJobEntity job, String tag, String hint) {
        StringBuilder sb = new StringBuilder();
        sb.append("（系统）等待任务已结束（jobId=").append(job.getJobId()).append("）：")
                .append(waitMessage(tag)).append("。\n");
        if (job.getLastProbeResult() != null && !job.getLastProbeResult().isBlank()) {
            sb.append("最近一次探测结果：\n").append(truncate(job.getLastProbeResult(), MAX_RESULT_CHARS)).append("\n");
        }
        if (AgentXJobEntity.TAG_CONDITION_INVALID.equals(tag)) {
            if (hint != null && !hint.isBlank()) {
                sb.append(hint).append("\n");
            }
            sb.append("请改用探测结果中真实存在的路径重写 until/failIf 后重新调用 wait_for；")
                    .append("给不出有效路径时，直接说明任务当前状态，不要重复等待同一条件。");
            return sb.toString();
        }
        if (AgentXJobEntity.TAG_CANCELLED.equals(tag)) {
            sb.append("请直接说明任务当前状态并给出已完成的结论，不要再次调用 wait_for。");
            return sb.toString();
        }
        sb.append("请基于上述结果继续完成原任务；若任务已完成，直接给出简洁结论，不要再次调用 wait_for。");
        return sb.toString();
    }

    /** 等待卡片/事件共用的作业视图。 */
    public Map<String, Object> waitPayload(AgentXJobEntity job) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("turnId", job.getTurnId());
        payload.put("jobId", job.getJobId());
        payload.put("toolCallId", job.getToolCallId());
        payload.put("reason", job.getReason());
        payload.put("probeTool", job.getProbeTool());
        payload.put("intervalSeconds", job.getIntervalSeconds());
        payload.put("attempts", job.getAttempts());
        payload.put("deadlineAt", job.getDeadlineAt());
        payload.put("nextCheckAt", job.getNextCheckAt());
        payload.put("lastResult", truncate(job.getLastProbeResult(), 2000));
        return payload;
    }

    public void emitWaitProgress(String sessionId, AgentXJobEntity job, String state, String message) {
        Map<String, Object> payload = waitPayload(job);
        payload.put("state", state);
        payload.put("message", message);
        eventPublisher.emit(sessionId, job.getTurnId(), AgentXEventType.WAIT_PROGRESS, payload);
    }

    public void emitSchedule(String sessionId, String turnId, String type, AgentXJobEntity job, String message) {
        Map<String, Object> payload = schedulePayload(job);
        payload.put("message", message);
        eventPublisher.emit(sessionId, turnId, type, payload);
    }

    public Map<String, Object> schedulePayload(AgentXJobEntity job) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobId", job.getJobId());
        payload.put("turnId", job.getTurnId());
        payload.put("kind", job.getKind());
        payload.put("status", job.getStatus());
        payload.put("summary", summaryOf(job));
        payload.put("reason", job.getReason());
        payload.put("scheduleAt", job.getScheduleAt());
        payload.put("nextCheckAt", job.getNextCheckAt());
        payload.put("deadlineAt", job.getDeadlineAt());
        payload.put("lastError", job.getLastError());
        return payload;
    }

    /** 会话内的定时任务视图（面板与工具共用）。 */
    public List<Map<String, Object>> scheduleViews(String sessionId) {
        return listSchedules(sessionId).stream().map(job -> {
            Map<String, Object> view = schedulePayload(job);
            view.put("taskPrompt", job.getTaskPrompt());
            view.put("createTime", job.getCreateTime());
            return view;
        }).toList();
    }

    /** 前端等待卡片使用的终态标识。 */
    public static String waitState(String tag) {
        if (tag == null) {
            return "failed";
        }
        return switch (tag) {
            case AgentXJobEntity.TAG_SATISFIED -> "satisfied";
            case AgentXJobEntity.TAG_FAIL_IF, AgentXJobEntity.TAG_PROBE_ERROR -> "failed";
            case AgentXJobEntity.TAG_DEADLINE, AgentXJobEntity.TAG_MAX_PROBES -> "timeout";
            case AgentXJobEntity.TAG_CONDITION_INVALID -> "invalid";
            case AgentXJobEntity.TAG_CANCELLED -> "cancelled";
            default -> "failed";
        };
    }

    /** 等待结束原因的短句，事件与恢复提示词共用。 */
    public static String waitMessage(String tag) {
        if (tag == null) {
            return "等待已结束";
        }
        return switch (tag) {
            case AgentXJobEntity.TAG_SATISFIED -> "等待条件已满足";
            case AgentXJobEntity.TAG_FAIL_IF -> "等待被判定为失败（failIf 命中）";
            case AgentXJobEntity.TAG_DEADLINE -> "等待已超过截止时间";
            case AgentXJobEntity.TAG_MAX_PROBES -> "探测次数已达上限";
            case AgentXJobEntity.TAG_PROBE_ERROR -> "探测连续失败";
            case AgentXJobEntity.TAG_CONDITION_INVALID -> "等待条件取不到值";
            case AgentXJobEntity.TAG_CANCELLED -> "用户取消了等待";
            default -> "等待已结束";
        };
    }

    // ---- 内部工具方法 ----

    private AgentXSessionEntity requireSession(String sessionId) {
        return sessionRepository.findById(sessionId)
                .filter(session -> !Boolean.TRUE.equals(session.getDeleted()))
                .orElseThrow(() -> new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在"));
    }

    private static String ownerOf(AgentXToolContext context) {
        String username = context.snapshot() == null || context.snapshot().user() == null
                ? null : context.snapshot().user().username();
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("缺少用户身份，无法登记作业");
        }
        return username;
    }

    private String writeSelection(AgentXToolContext context) {
        try {
            return objectMapper.writeValueAsString(context.selection());
        } catch (Exception e) {
            log.warn("AgentX 作业上下文选择序列化失败，按默认授权执行: {}", e.getMessage());
            return null;
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("作业参数序列化失败: " + e.getMessage());
        }
    }

    private static Map<String, Object> conditionMap(ProbeCondition.Condition condition) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("path", condition.path());
        map.put("op", condition.op());
        map.put("value", condition.value());
        return map;
    }

    /**
     * 定时任务展示用的一行摘要：优先用登记时的 summary，旧数据从任务说明首个分句推断。
     * <p>
     * 任务说明是写给模型执行的长指令（「执行消息推送：调用 send_message 工具，…」），
     * 直接展示会占满提示条；首个分句通常就是用户在说「要做什么」。
     */
    public static String summaryOf(AgentXJobEntity job) {
        if (job == null) {
            return "";
        }
        String summary = job.getSummary();
        if (summary != null && !summary.isBlank()) {
            return clip(summary, MAX_SUMMARY_CHARS);
        }
        return deriveSummary(job.getTaskPrompt());
    }

    static String deriveSummary(String taskPrompt) {
        if (taskPrompt == null) {
            return "";
        }
        String text = taskPrompt.replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) {
            return "";
        }
        for (int i = 0; i < text.length(); i++) {
            if (SUMMARY_BREAKS.indexOf(text.charAt(i)) >= 0) {
                String head = text.substring(0, i).trim();
                return head.isEmpty() ? clip(text, MAX_SUMMARY_CHARS) : clip(head, MAX_SUMMARY_CHARS);
            }
        }
        return clip(text, MAX_SUMMARY_CHARS);
    }

    private static String clip(String value, int max) {
        String text = value == null ? "" : value.trim();
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
