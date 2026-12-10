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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.repository.AutomationRepository;
import cn.xjbpm.rule.repository.AutomationRunRepository;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.AutomationEntity;
import cn.xjbpm.rule.repository.entity.AutomationRunEntity;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.AiModelService;
import cn.xjbpm.rule.service.AttachmentAccessService;
import cn.xjbpm.rule.service.AutomationScheduleService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AiProviderVO;
import cn.xjbpm.rule.vo.AutomationVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.CronExpression;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 自动化任务管理 API
 * <p>
 * 普通用户只能看到和管理自己的自动化；管理员可管理全部，但执行身份始终是创建者。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ANY)
@RestController
@RequestMapping("/manage/ruleflow/automation")
@RequiredArgsConstructor
public class AutomationManageApi {

    private static final java.util.regex.Pattern SKILL_KEY =
            java.util.regex.Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
    private static final int MAX_SKILL_KEYS = 50;

    private final AutomationRepository automationRepository;
    private final AutomationRunRepository runRepository;
    private final ChatAttachmentRepository attachmentRepository;
    private final cn.xjbpm.rule.service.AgentSessionOwnerLookup agentSessionOwnerLookup;
    private final AttachmentAccessService attachmentAccessService;
    private final AiModelService aiModelService;
    private final AutomationScheduleService scheduleService;
    private final cn.xjbpm.rule.service.AutomationExecuteService executeService;
    private final LlmProperties llmProperties;

    @PostMapping("/page")
    public ResultVO<PageVO<AutomationVO.ListItem>> page(@RequestBody PageParam request) {
        Pageable pageable = org.springframework.data.domain.PageRequest.of(
                request.getPageNumber(),
                request.getPageSize(),
                Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<AutomationEntity> page = UserContext.isAdmin()
                ? automationRepository.findAll(pageable)
                : automationRepository.findByOwnerId(UserContext.stamp(), pageable);
        Page<AutomationVO.ListItem> items = page.map(this::toListItem);
        return ResultVO.success(PageVO.of(items));
    }

    /**
     * 模型是否在 {@code service.llm.allowed-models} 白名单内：支持 model 或 providerId/model，空列表不限制。
     */
    private boolean isModelAllowed(Long providerId, String model) {
        List<String> allowed = llmProperties.getAllowedModels();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        for (String rule : allowed) {
            if (rule == null || rule.isBlank()) {
                continue;
            }
            String trimmed = rule.trim();
            if (trimmed.equalsIgnoreCase(model)) {
                return true;
            }
            int slash = trimmed.indexOf('/');
            if (slash > 0 && providerId != null) {
                String providerPart = trimmed.substring(0, slash).trim();
                String modelPart = trimmed.substring(slash + 1).trim();
                if (providerPart.equals(String.valueOf(providerId)) && modelPart.equalsIgnoreCase(model)) {
                    return true;
                }
            }
        }
        return false;
    }

    @PostMapping("/save")
    public ResultVO<Long> save(@Valid @RequestBody AutomationVO.SaveRequest req) {
        // 校验模型：必须存在于当前可用模型列表，且不在服务端白名单外
        List<AiProviderVO.ModelInfo> models = aiModelService.fetchAllModels();
        AiProviderVO.ModelInfo selectedModel = models.stream()
                .filter(m -> req.getModel().equals(m.getId())
                        && (req.getProviderId() == null || req.getProviderId().equals(m.getProviderId())))
                .findFirst()
                .orElse(null);
        if (selectedModel == null) {
            return ResultVO.fail("模型不可用或已停用：" + req.getModel());
        }
        if (!isModelAllowed(selectedModel.getProviderId(), req.getModel())) {
            return ResultVO.fail("模型不在允许调用列表内：" + req.getModel());
        }

        // 校验 cron(CUSTOM 模式)
        if ("CUSTOM".equals(req.getScheduleType())) {
            if (req.getCronExpression() == null || !CronExpression.isValidExpression(req.getCronExpression())) {
                return ResultVO.fail("Cron 表达式无效");
            }
        }

        // 校验时区
        try {
            ZoneId.of(req.getTimeZone());
        } catch (Exception e) {
            return ResultVO.fail("时区无效：" + req.getTimeZone());
        }

        // 校验到期时间
        if (Boolean.TRUE.equals(req.getExpiryEnabled()) && req.getExpiresAt() != null) {
            if (req.getExpiresAt().isBefore(LocalDateTime.now())) {
                return ResultVO.fail("到期时间必须大于当前时间");
            }
        }

        AutomationEntity entity;
        String owner;
        if (req.getId() != null) {
            // 更新：普通用户只能改自己的任务，归属不随编辑变化
            entity = requireOwned(req.getId());
            owner = entity.getOwnerId() == null || entity.getOwnerId().isBlank()
                    ? UserContext.stamp() : entity.getOwnerId();
            // 乐观锁校验
            if (req.getVersion() != null && !req.getVersion().equals(entity.getVersion())) {
                return ResultVO.fail("数据已被修改，请刷新后重试");
            }
        } else {
            // 创建：归属当前用户
            entity = new AutomationEntity();
            owner = UserContext.stamp();
            entity.setOwnerId(owner);
        }

        // 校验附件：必须是任务 owner 自己的文件，防止把他人附件注入定时任务
        if (req.getAttachmentIds() != null && !req.getAttachmentIds().isBlank()) {
            List<Long> ids = parseIds(req.getAttachmentIds());
            List<ChatAttachmentEntity> found = attachmentRepository.findAllById(ids);
            if (found.size() != Set.copyOf(ids).size()) {
                return ResultVO.fail("附件 ID 不存在");
            }
            for (ChatAttachmentEntity attachment : found) {
                if (!attachmentAccessService.isOwnedBy(attachment, owner)) {
                    return ResultVO.fail("无权使用附件：" + attachment.getId());
                }
            }
        }

        // 校验技能标识：与 AgentX 目录的 skillKey 对齐，非法字符会让本轮技能过滤静默失配
        String skillKeys = null;
        if (req.getSkillKeys() != null && !req.getSkillKeys().isBlank()) {
            java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
            for (String part : req.getSkillKeys().split(",")) {
                String key = part.trim();
                if (key.isEmpty()) {
                    continue;
                }
                if (!SKILL_KEY.matcher(key).matches()) {
                    return ResultVO.fail("技能标识无效：" + key);
                }
                keys.add(key);
                if (keys.size() >= MAX_SKILL_KEYS) {
                    break;
                }
            }
            skillKeys = keys.isEmpty() ? null : String.join(",", keys);
        }

        // MERGED 模式必须使用任务 owner 自己的 AgentX 会话
        if ("MERGED".equals(req.getOutputMode()) && req.getSessionId() != null && !req.getSessionId().isBlank()) {
            boolean owned = agentSessionOwnerLookup.ownerOf(req.getSessionId())
                    .map(owner::equals)
                    .orElse(true);
            if (!owned) {
                return ResultVO.fail("无权使用该会话");
            }
        }

        // 赋值
        entity.setName(req.getName());
        entity.setPromptText(req.getPromptText());
        entity.setModel(req.getModel());
        entity.setProviderId(req.getProviderId());
        entity.setAttachmentIds(req.getAttachmentIds());
        entity.setSkillKeys(skillKeys);
        entity.setScheduleType(req.getScheduleType());
        entity.setScheduleTime(req.getScheduleTime());
        entity.setWeekDays(req.getWeekDays());
        entity.setDayOfMonth(req.getDayOfMonth());
        entity.setTimeZone(req.getTimeZone());
        entity.setExpiryEnabled(req.getExpiryEnabled());
        entity.setExpiresAt(req.getExpiresAt());
        entity.setOutputMode(req.getOutputMode());
        entity.setSessionId("MERGED".equals(req.getOutputMode()) ? req.getSessionId() : null);
        entity.setUnattended(req.getUnattended());

        // 生成 cron
        String cron = scheduleService.buildCron(entity);
        entity.setCronExpression(cron);

        entity = automationRepository.save(entity);

        // 注册调度
        if (Boolean.TRUE.equals(entity.getEnabled())) {
            scheduleService.schedule(entity);
        }

        log.info("自动化保存成功：id={}, name={}, owner={}", entity.getId(), entity.getName(), owner);
        return ResultVO.success(entity.getId());
    }

    private List<Long> parseIds(String raw) {
        return java.util.Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(Long::parseLong)
                .collect(Collectors.toList());
    }

    /**
     * 读取自动化并校验归属；越权与不存在都返回 404，避免探测他人任务
     */
    private AutomationEntity requireOwned(Long id) {
        AutomationEntity entity = id == null ? null : automationRepository.findById(id).orElse(null);
        if (entity == null || !UserContext.canAccessOwner(entity.getOwnerId())) {
            throw NotFoundException.of("自动化");
        }
        return entity;
    }

    @PostMapping("/delete")
    public ResultVO<Void> delete(@RequestBody java.util.Map<String, Long> body) {
        Long id = body.get("id");
        AutomationEntity entity = requireOwned(id);
        entity.setEnabled(false);
        automationRepository.save(entity);
        scheduleService.unschedule(id);
        log.info("自动化删除成功：id={}", id);
        return ResultVO.success(null);
    }

    @PostMapping("/toggle")
    public ResultVO<Void> toggle(@RequestBody java.util.Map<String, Object> body) {
        Long id = Long.valueOf(body.get("id").toString());
        Boolean enabled = Boolean.valueOf(body.get("enabled").toString());
        AutomationEntity entity = requireOwned(id);
        entity.setEnabled(enabled);
        automationRepository.save(entity);
        if (Boolean.TRUE.equals(enabled)) {
            scheduleService.schedule(entity);
        } else {
            scheduleService.unschedule(id);
        }
        log.info("自动化切换成功：id={}, enabled={}", id, enabled);
        return ResultVO.success(null);
    }

    @PostMapping("/run-now")
    public ResultVO<Long> runNow(@RequestBody java.util.Map<String, Long> body) {
        Long id = body.get("id");
        AutomationEntity entity = requireOwned(id);
        if (!Boolean.TRUE.equals(entity.getEnabled())) {
            return ResultVO.fail("自动化未启用");
        }
        executeService.trigger(id, "MANUAL");
        log.info("手动执行自动化：id={}, operator={}", id, UserContext.getUsername());
        return ResultVO.success(null);
    }

    @PostMapping("/runs")
    public ResultVO<PageVO<AutomationVO.RunVO>> runs(@RequestBody PageParam request) {
        Long automationId = request.getAutomationId();
        if (automationId == null) {
            return ResultVO.success(PageVO.of(Page.empty(PageRequest.of(0, request.getPageSize()))));
        }
        requireOwned(automationId);
        Pageable pageable = org.springframework.data.domain.PageRequest.of(
                request.getPageNumber(),
                request.getPageSize(),
                Sort.by(Sort.Direction.DESC, "startedAt"));
        Page<AutomationRunEntity> page = runRepository.findByAutomationId(automationId, pageable);
        Page<AutomationVO.RunVO> voPage = page.map(this::toRunVO);
        return ResultVO.success(PageVO.of(voPage));
    }

    @PostMapping("/detail")
    public ResultVO<AutomationVO.Detail> detail(@RequestBody java.util.Map<String, Long> body) {
        AutomationEntity entity = requireOwned(body.get("id"));
        return ResultVO.success(toDetail(entity));
    }

    private AutomationVO.ListItem toListItem(AutomationEntity entity) {
        AutomationVO.ListItem item = new AutomationVO.ListItem();
        item.setId(entity.getId());
        item.setName(entity.getName());
        item.setOwnerId(entity.getOwnerId());
        item.setModel(entity.getModel());
        item.setVersion(entity.getVersion());
        item.setLastRunAt(entity.getLastRunAt());
        item.setLastRunStatus(entity.getLastRunStatus());
        item.setNextFireTime(scheduleService.getNextFireTime(entity.getId()));

        // 状态
        if (Boolean.TRUE.equals(entity.getExpiryEnabled()) && entity.getExpiresAt() != null
                && entity.getExpiresAt().isBefore(LocalDateTime.now())) {
            item.setStatus("expired");
        } else if (Boolean.TRUE.equals(entity.getEnabled())) {
            item.setStatus("enabled");
        } else {
            item.setStatus("paused");
        }

        // 计划描述
        item.setScheduleDescription(formatSchedule(entity));

        return item;
    }

    private AutomationVO.Detail toDetail(AutomationEntity entity) {
        AutomationVO.Detail detail = new AutomationVO.Detail();
        detail.setId(entity.getId());
        detail.setName(entity.getName());
        detail.setOwnerId(entity.getOwnerId());
        detail.setPromptText(entity.getPromptText());
        detail.setModel(entity.getModel());
        detail.setProviderId(entity.getProviderId());
        detail.setAttachmentIds(entity.getAttachmentIds());
        detail.setSkillKeys(entity.getSkillKeys());
        detail.setScheduleType(entity.getScheduleType());
        detail.setScheduleTime(entity.getScheduleTime());
        detail.setWeekDays(entity.getWeekDays());
        detail.setDayOfMonth(entity.getDayOfMonth());
        detail.setCronExpression(entity.getCronExpression());
        detail.setTimeZone(entity.getTimeZone());
        detail.setExpiryEnabled(entity.getExpiryEnabled());
        detail.setExpiresAt(entity.getExpiresAt());
        detail.setOutputMode(entity.getOutputMode());
        detail.setSessionId(entity.getSessionId());
        detail.setUnattended(entity.getUnattended());
        detail.setEnabled(entity.getEnabled());
        detail.setVersion(entity.getVersion());
        detail.setCreatedAt(entity.getCreatedAt());
        detail.setUpdatedAt(entity.getUpdatedAt());
        return detail;
    }

    private AutomationVO.RunVO toRunVO(AutomationRunEntity entity) {
        AutomationVO.RunVO vo = new AutomationVO.RunVO();
        vo.setId(entity.getId());
        vo.setAutomationId(entity.getAutomationId());
        vo.setSessionId(entity.getSessionId());
        vo.setTriggerType(entity.getTriggerType());
        vo.setStatus(entity.getStatus());
        vo.setStartedAt(entity.getStartedAt());
        vo.setFinishedAt(entity.getFinishedAt());
        vo.setErrorMsg(entity.getErrorMsg());
        vo.setIterations(entity.getIterations());
        return vo;
    }

    private String formatSchedule(AutomationEntity entity) {
        StringBuilder sb = new StringBuilder();
        sb.append(entity.getScheduleTime());
        switch (entity.getScheduleType()) {
            case "DAILY" -> sb.append(" 每天");
            case "WEEKLY" -> sb.append(" 每周").append(entity.getWeekDays());
            case "MONTHLY" -> sb.append(" 每月").append(entity.getDayOfMonth()).append("日");
            case "CUSTOM" -> sb.append(" Cron:").append(entity.getCronExpression());
        }
        sb.append(" ").append(entity.getTimeZone());
        return sb.toString();
    }

    @lombok.Data
    public static class PageParam {
        private static final int MAX_PAGE_SIZE = 100;

        private int current = 1;
        private int pageSize = 20;
        private Long automationId;

        public int getPageNumber() {
            return Math.max(0, current - 1);
        }

        public int getPageSize() {
            return Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        }
    }
}
