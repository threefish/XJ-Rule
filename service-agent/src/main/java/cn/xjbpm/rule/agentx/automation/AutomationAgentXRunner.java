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
package cn.xjbpm.rule.agentx.automation;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.chat.AgentXChatService;
import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventObserver;
import cn.xjbpm.rule.agentx.stream.AgentXEventObserverRegistry;
import cn.xjbpm.rule.agentx.stream.AgentXEventRecord;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.channel.AgentXAttachmentManifest;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.AutomationRunEntity;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.service.AutomationAgentRunner;
import cn.xjbpm.rule.service.AutomationAgentRunner.RunOutcome;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import cn.xjbpm.rule.service.llm.LlmUsageSource;
import cn.xjbpm.rule.vo.AgentXChatVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 自动化在 AgentX 上的无头执行。
 * <p>
 * 与 Web 端共用同一套会话、工具与事件：先按任务归属建会话，再开一轮并同步等待终态。
 * 无人值守时没有真人可以审批或回答，因此：
 * <ul>
 *   <li>工具审批一律自动拒绝（计划退出例外，按无人值守「自行决策继续」放行）；</li>
 *   <li>提问自动回答「定时执行中无法向用户提问，请自行决策继续」；</li>
 *   <li>{@code wait_for} 挂起按本轮成功收尾，作业恢复后的轮次仍由本观察者接管。</li>
 * </ul>
 * 审批应答不能在本轮还占着会话槽位时发起（会 CODE_BUSY），所以统一在收到
 * {@code run_suspended}、轮次让出槽位后再提交，并对短暂的忙态做重试。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class AutomationAgentXRunner implements AutomationAgentRunner {

    static final String ANSWER_UNATTENDED = "定时执行中无法向用户提问，请自行决策继续";
    static final String REJECT_UNATTENDED = "无人值守执行中，此工具需要人工审批，已被自动拒绝";
    static final String REJECT_NOT_UNATTENDED = "无人值守未开启，此工具调用被自动拒绝";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Set<String> WATCHED = Set.of(
            AgentXEventType.RUN_STARTED,
            AgentXEventType.RUN_FINISHED,
            AgentXEventType.RUN_ERROR,
            AgentXEventType.RUN_SUSPENDED,
            AgentXEventType.APPROVAL_REQUIRED,
            AgentXEventType.QUESTION_ASKED,
            AgentXEventType.CONTEXT_USAGE);
    private static final long BUSY_RETRY_MILLIS = 200L;
    private static final long BACKGROUND_RESPONSE_WINDOW_MILLIS = 60_000L;

    private final AgentXSessionService sessionService;
    private final AgentXChatService chatService;
    private final AgentXEventObserverRegistry observerRegistry;
    private final ChatAttachmentRepository attachmentRepository;
    private final AttachmentAccessService attachmentAccessService;
    private final RuleServiceProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService responder;

    public AutomationAgentXRunner(AgentXSessionService sessionService,
                                  @Lazy AgentXChatService chatService,
                                  AgentXEventObserverRegistry observerRegistry,
                                  ChatAttachmentRepository attachmentRepository,
                                  AttachmentAccessService attachmentAccessService,
                                  RuleServiceProperties properties,
                                  ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.chatService = chatService;
        this.observerRegistry = observerRegistry;
        this.attachmentRepository = attachmentRepository;
        this.attachmentAccessService = attachmentAccessService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.responder = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "agentx-automation-responder");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 同步执行一次自动化，返回本次迭代次数；{@code waiting=true} 表示本轮以 wait_for 挂起收尾，
     * 作业恢复后的轮次仍由后台观察者接管。
     */
    @Override
    public RunOutcome run(AutomationEntity entity, AutomationRunEntity run, String sessionId, String owner) {
        if (UserContext.current() == null) {
            throw new IllegalStateException("自动化执行缺少用户上下文");
        }
        if (entity.getModel() == null || entity.getModel().isBlank()) {
            throw new IllegalStateException("自动化未选择模型");
        }
        AgentXPermissionPolicy policy = policyOf(entity);
        AgentXSessionEntity session = sessionService.ensure(owner, sessionId, titleOf(entity),
                entity.getModel(), entity.getProviderId(), policy.mode().name(),
                policy.mode() == AgentXPermissionMode.SELECTIVE ? policy.toolsJson() : null);
        // 计划模式会拦下全部写工具，定时任务必须关闭；合并模式的历史会话也可能被用户打开过计划模式
        if (Boolean.TRUE.equals(session.getPlanMode())) {
            sessionService.updatePlanMode(sessionId, false);
        }
        List<AgentXAttachmentManifest.AttachmentRef> attachments = prepareAttachments(entity, sessionId, owner);
        String userContent = buildUserContent(entity, attachments);

        BlockingQueue<AgentXEventRecord> queue = new LinkedBlockingQueue<>();
        RunObserver observer = new RunObserver(queue);
        observerRegistry.register(sessionId, observer);
        boolean sent = false;
        try {
            AgentXChatVO.SendResult started;
            LlmBillingContext.set(new LlmBillingSubject(owner, LlmUsageSource.AUTOMATION, sessionId,
                    entity.getId(), run == null ? null : String.valueOf(run.getId())));
            try {
                started = chatService.send(owner, sessionId, entity.getModel(), entity.getProviderId(),
                        userContent, selectionOf(entity), Boolean.FALSE, policy);
                sent = true;
            } finally {
                LlmBillingContext.clear();
            }
            String turnId = started.getTurnId();
            if (turnId == null || turnId.isBlank()) {
                throw new IllegalStateException("智能助手未返回轮次标识");
            }
            log.info("自动化轮次已受理: automationId={}, sessionId={}, turnId={}, owner={}, policy={}",
                    entity.getId(), sessionId, turnId, owner, policy.describe());
            return awaitTerminal(sessionId, turnId, owner, entity, queue, observer);
        } catch (RuntimeException e) {
            if (sent) {
                stopQuietly(sessionId);
            }
            observerRegistry.unregister(sessionId, observer);
            throw e;
        }
    }

    /** 无人值守口径 → 轮次权限：AUTO 免审批（DDL 仍会被自动拒绝），未开启无人值守则每个工具都需审批。 */
    static AgentXPermissionPolicy policyOf(AutomationEntity entity) {
        return Boolean.TRUE.equals(entity.getUnattended())
                ? new AgentXPermissionPolicy(AgentXPermissionMode.AUTO, null)
                : new AgentXPermissionPolicy(AgentXPermissionMode.SELECTIVE, null, null, true);
    }

    private RunOutcome awaitTerminal(String sessionId, String turnId, String owner, AutomationEntity entity,
                                     BlockingQueue<AgentXEventRecord> queue, RunObserver observer) {
        boolean unattended = Boolean.TRUE.equals(entity.getUnattended());
        int iterations = 0;
        int timeoutMinutes = timeoutMinutes();
        long deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(timeoutMinutes);
        AgentXEventRecord pendingApproval = null;
        AgentXEventRecord pendingQuestion = null;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                throw new IllegalStateException("执行超时（超过 " + timeoutMinutes + " 分钟），已中止");
            }
            AgentXEventRecord record;
            try {
                record = queue.poll(Math.min(remain, 1000L), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("自动化等待被中断，已中止");
            }
            if (record == null || !turnId.equals(record.turnId())) {
                continue;
            }
            switch (record.type()) {
                case AgentXEventType.CONTEXT_USAGE -> {
                    if (isParentUsage(record)) {
                        iterations++;
                    }
                }
                case AgentXEventType.APPROVAL_REQUIRED -> pendingApproval = record;
                case AgentXEventType.QUESTION_ASKED -> {
                    if (!"wait".equals(payloadText(record, "kind"))) {
                        pendingQuestion = record;
                    }
                }
                case AgentXEventType.RUN_SUSPENDED -> {
                    if (pendingApproval != null) {
                        respondApproval(sessionId, turnId, owner, unattended, pendingApproval);
                        pendingApproval = null;
                        deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(timeoutMinutes);
                    } else if (pendingQuestion != null) {
                        respondQuestion(sessionId, turnId, owner, deadline);
                        pendingQuestion = null;
                        deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(timeoutMinutes);
                    } else {
                        observer.toBackground(backgroundHandler(sessionId, turnId, owner, entity, observer));
                        log.info("自动化进入等待挂起，后续轮次转后台接管: sessionId={}, turnId={}", sessionId, turnId);
                        return new RunOutcome(iterations, true);
                    }
                }
                case AgentXEventType.RUN_FINISHED -> {
                    observerRegistry.unregister(sessionId, observer);
                    return new RunOutcome(iterations, false);
                }
                case AgentXEventType.RUN_ERROR -> {
                    // 观察者由 run() 的异常出口统一注销，避免重复回调
                    throw new IllegalStateException(errorMessage(record));
                }
                default -> {
                }
            }
        }
    }

    /**
     * 等待作业恢复期间没有前台线程：审批/提问改为提交到后台应答线程，避免阻塞事件发布。
     */
    private Consumer<AgentXEventRecord> backgroundHandler(String sessionId, String turnId, String owner,
                                                          AutomationEntity entity, RunObserver observer) {
        boolean unattended = Boolean.TRUE.equals(entity.getUnattended());
        AtomicReference<AgentXEventRecord> approval = new AtomicReference<>();
        AtomicReference<AgentXEventRecord> question = new AtomicReference<>();
        return record -> {
            if (!turnId.equals(record.turnId())) {
                return;
            }
            switch (record.type()) {
                case AgentXEventType.APPROVAL_REQUIRED -> approval.set(record);
                case AgentXEventType.QUESTION_ASKED -> {
                    if (!"wait".equals(payloadText(record, "kind"))) {
                        question.set(record);
                    }
                }
                case AgentXEventType.RUN_SUSPENDED -> {
                    AgentXEventRecord pendingApproval = approval.getAndSet(null);
                    AgentXEventRecord pendingQuestion = question.getAndSet(null);
                    if (pendingApproval != null) {
                        submitBackground(() -> respondApproval(sessionId, turnId, owner, unattended,
                                pendingApproval));
                    } else if (pendingQuestion != null) {
                        submitBackground(() -> respondQuestion(sessionId, turnId, owner,
                                System.currentTimeMillis() + BACKGROUND_RESPONSE_WINDOW_MILLIS));
                    }
                }
                case AgentXEventType.RUN_FINISHED, AgentXEventType.RUN_ERROR ->
                        observerRegistry.unregister(sessionId, observer);
                default -> {
                }
            }
        };
    }

    private void submitBackground(Runnable task) {
        responder.submit(() -> {
            try {
                task.run();
            } catch (Exception e) {
                log.warn("自动化后台应答失败: {}", e.getMessage(), e);
            }
        });
    }

    private void respondApproval(String sessionId, String turnId, String owner, boolean unattended,
                                 AgentXEventRecord record) {
        String kind = payloadText(record, "kind");
        // 计划退出没有真人可确认，按无人值守「自行决策继续」放行；其余审批一律拒绝
        boolean confirmed = ToolNames.PLAN_EXIT.equals(kind);
        String reason = confirmed ? null : (unattended ? REJECT_UNATTENDED : REJECT_NOT_UNATTENDED);
        long deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(timeoutMinutes());
        callWithBusyRetry(() -> chatService.approve(owner, sessionId, turnId, confirmed, reason), deadline);
        log.info("自动化自动处理工具确认: sessionId={}, turnId={}, kind={}, confirmed={}",
                sessionId, turnId, kind, confirmed);
    }

    private void respondQuestion(String sessionId, String turnId, String owner, long deadline) {
        callWithBusyRetry(() -> chatService.answer(owner, sessionId, turnId, ANSWER_UNATTENDED, null), deadline);
        log.info("自动化自动回答提问: sessionId={}, turnId={}", sessionId, turnId);
    }

    /**
     * 审批入口要求会话槽位空闲：终态事件先于 lease.release() 广播，因此这里对短暂 CODE_BUSY 重试。
     */
    private void callWithBusyRetry(Runnable action, long deadline) {
        while (true) {
            try {
                action.run();
                return;
            } catch (AgentXException e) {
                if (!AgentXException.CODE_BUSY.equals(e.getCode())) {
                    throw e;
                }
                if (System.currentTimeMillis() > deadline) {
                    throw new IllegalStateException("等待轮次让出会话超时，已中止");
                }
                try {
                    Thread.sleep(BUSY_RETRY_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("自动化应答被中断，已中止");
                }
            }
        }
    }

    /**
     * 附件必须属于任务创建者；复制到本轮会话，工具侧「会话内文件」校验才能读到。
     * 合并模式按存储路径去重，避免每次执行重复登记同一文件。
     */
    private List<AgentXAttachmentManifest.AttachmentRef> prepareAttachments(AutomationEntity entity,
                                                                            String sessionId, String owner) {
        if (entity.getAttachmentIds() == null || entity.getAttachmentIds().isBlank()) {
            return List.of();
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String raw : entity.getAttachmentIds().split(",")) {
            String value = raw.trim();
            if (value.isEmpty()) {
                continue;
            }
            try {
                ids.add(Long.parseLong(value));
            } catch (NumberFormatException e) {
                throw new IllegalStateException("附件 ID 无效：" + value);
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, ChatAttachmentEntity> found = new LinkedHashMap<>();
        attachmentRepository.findAllById(ids).forEach(item -> found.put(item.getId(), item));
        if (found.size() != ids.size()) {
            throw new IllegalStateException("附件不存在，已中止执行");
        }
        Map<String, Long> existing = new LinkedHashMap<>();
        for (ChatAttachmentEntity item : attachmentRepository.findBySessionIdOrderByCreateTimeDesc(sessionId)) {
            if (item.getStoragePath() != null) {
                existing.putIfAbsent(item.getStoragePath(), item.getId());
            }
        }
        List<AgentXAttachmentManifest.AttachmentRef> refs = new ArrayList<>();
        for (Long id : ids) {
            ChatAttachmentEntity source = found.get(id);
            if (!attachmentAccessService.isOwnedBy(source, owner)) {
                throw new IllegalStateException("无权使用附件：" + id);
            }
            Long fileId = existing.get(source.getStoragePath());
            if (fileId == null) {
                ChatAttachmentEntity copy = new ChatAttachmentEntity();
                copy.setSessionId(sessionId);
                copy.setOwnerId(owner);
                copy.setOriginalName(source.getOriginalName());
                copy.setStoragePath(source.getStoragePath());
                copy.setMimeType(source.getMimeType());
                copy.setFileSize(source.getFileSize() == null ? 0L : source.getFileSize());
                copy.setContentText(source.getContentText());
                copy.setDataUri(source.getDataUri());
                fileId = attachmentRepository.save(copy).getId();
                existing.put(source.getStoragePath(), fileId);
            }
            refs.add(new AgentXAttachmentManifest.AttachmentRef(fileId, source.getOriginalName(),
                    source.getMimeType(), source.getFileSize() == null ? 0L : source.getFileSize()));
        }
        return refs;
    }

    private String buildUserContent(AutomationEntity entity,
                                    List<AgentXAttachmentManifest.AttachmentRef> attachments) {
        StringBuilder sb = new StringBuilder(entity.getPromptText() == null ? "" : entity.getPromptText());
        sb.append("\n\n[消息生成时间：").append(LocalDateTime.now().format(TIME))
                .append(' ').append(entity.getTimeZone()).append("，仅对该条消息有效]");
        if (!attachments.isEmpty()) {
            sb.append("\n本次任务附带").append(AgentXAttachmentManifest.summaryRefs(attachments))
                    .append("，已登记为本轮附件。\n");
            sb.append(AgentXAttachmentManifest.renderRefs(attachments));
        }
        return sb.toString();
    }

    static AgentXSelection selectionOf(AutomationEntity entity) {
        String raw = entity.getSkillKeys();
        if (raw == null || raw.isBlank()) {
            return AgentXSelection.empty();
        }
        List<String> skills = Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(key -> !key.isEmpty())
                .distinct()
                .toList();
        return new AgentXSelection(skills, List.of(), List.of(), List.of());
    }

    private String titleOf(AutomationEntity entity) {
        String name = entity.getName() == null || entity.getName().isBlank() ? "自动化任务" : entity.getName();
        String title = "INDEPENDENT".equals(entity.getOutputMode())
                ? name + " " + LocalDateTime.now().format(TIME) : name;
        return title.length() <= 200 ? title : title.substring(0, 200);
    }

    private boolean isParentUsage(AgentXEventRecord record) {
        JsonNode root = readJson(record.payloadJson());
        return root == null || !root.hasNonNull("source");
    }

    private String payloadText(AgentXEventRecord record, String field) {
        JsonNode root = readJson(record.payloadJson());
        return root == null ? "" : root.path(field).asText("");
    }

    private String errorMessage(AgentXEventRecord record) {
        JsonNode root = readJson(record.payloadJson());
        String message = root == null ? null : root.path("message").asText(null);
        String title = root == null ? null : root.path("title").asText(null);
        if (message != null && !message.isBlank()) {
            return title == null || title.isBlank() ? message : title + "：" + message;
        }
        return "模型运行失败，未返回错误详情";
    }

    private JsonNode readJson(String json) {
        try {
            return json == null || json.isBlank() ? null : objectMapper.readTree(json);
        } catch (Exception e) {
            log.debug("自动化事件负载解析失败: {}", e.getMessage());
            return null;
        }
    }

    private void stopQuietly(String sessionId) {
        try {
            chatService.stopBySession(sessionId);
        } catch (Exception e) {
            log.debug("自动化取消轮次未生效: sessionId={}, reason={}", sessionId, e.getMessage());
        }
    }

    private int timeoutMinutes() {
        Integer minutes = properties.getAutomationRunningTimeoutMinutes();
        return minutes == null || minutes < 1 ? 120 : minutes;
    }

    @PreDestroy
    public void shutdown() {
        responder.shutdownNow();
    }

    /** 只收关注的事件，其余增量事件直接丢弃；事件发布线程上必须快速返回。 */
    private static final class RunObserver implements AgentXEventObserver {

        private final BlockingQueue<AgentXEventRecord> queue;
        private volatile boolean background;
        private volatile Consumer<AgentXEventRecord> backgroundHandler;

        private RunObserver(BlockingQueue<AgentXEventRecord> queue) {
            this.queue = queue;
        }

        @Override
        public void onEvent(AgentXEventRecord record) {
            if (record == null || !WATCHED.contains(record.type())) {
                return;
            }
            if (background) {
                Consumer<AgentXEventRecord> handler = backgroundHandler;
                if (handler != null) {
                    handler.accept(record);
                }
                return;
            }
            queue.offer(record);
        }

        private void toBackground(Consumer<AgentXEventRecord> handler) {
            this.backgroundHandler = handler;
            this.background = true;
            queue.clear();
        }
    }
}
