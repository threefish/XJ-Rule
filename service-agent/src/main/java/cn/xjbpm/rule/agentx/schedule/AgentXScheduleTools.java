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

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定时任务三件套：设定、取消、查看。
 * <p>
 * 时间一律按服务器默认时区解释；到点后由扫描器开启新轮次执行任务说明。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class AgentXScheduleTools {

    public static final String SCHEDULE_TASK = "schedule_task";
    public static final String CANCEL_SCHEDULE = "cancel_schedule";
    public static final String LIST_SCHEDULES = "list_schedules";

    private static final DateTimeFormatter HUMAN = TimeFormats.DATE_TIME_FORMATTER;

    private AgentXScheduleTools() {
    }

    public static final class ScheduleTaskTool extends AgentXTool {

        private final AgentXToolContext toolContext;
        private final AgentXScheduleService scheduleService;
        private final AgentXProperties properties;

        public ScheduleTaskTool(AgentXToolContext context, AgentXScheduleService scheduleService,
                                AgentXProperties properties) {
            super(Spec.write(SCHEDULE_TASK,
                    "设定一次性定时任务：到点后在本会话开启新一轮，按 task 的说明继续执行。"
                            + "只用于用户明确要求「几点/多久之后做某事」；不要用它替代普通回复。",
                    schema()), context);
            this.toolContext = context;
            this.scheduleService = scheduleService;
            this.properties = properties;
        }

        private static Map<String, Object> schema() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("scheduleAt", Map.of("type", "string",
                    "description", "触发时间，格式 yyyy-MM-dd HH:mm:ss（当地时间），也接受 ISO-8601"));
            properties.put("summary", Map.of("type", "string",
                    "description", "一句话摘要（不超过 20 字），用于在会话里展示这次定时任务，"
                            + "只写做什么，如「查询成都天气」「提醒吃饭」；不要写执行细节"));
            properties.put("task", Map.of("type", "string",
                    "description", "到点后要执行的任务，写清楚目标、对象和期望结果，模型届时据此继续"));
            properties.put("reason", Map.of("type", "string",
                    "description", "可选，一句话说明为什么定时"));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            schema.put("required", List.of("scheduleAt", "summary", "task"));
            return schema;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            String raw = text(input.get("scheduleAt"));
            if (raw.isEmpty()) {
                throw new IllegalArgumentException("scheduleAt 不能为空，格式 yyyy-MM-dd HH:mm:ss");
            }
            String task = text(input.get("task"));
            if (task.isEmpty()) {
                throw new IllegalArgumentException("task 不能为空：写清楚到点后要做什么");
            }
            LocalDateTime scheduledAt = parseWhen(raw);
            LocalDateTime now = LocalDateTime.now();
            if (!scheduledAt.isAfter(now)) {
                throw new IllegalArgumentException("触发时间必须晚于当前时间（现在 "
                        + now.format(HUMAN) + "）");
            }
            int horizon = Math.max(1, properties.getJobScheduleHorizonMinutes());
            if (scheduledAt.isAfter(now.plusMinutes(horizon))) {
                throw new IllegalArgumentException("触发时间超出允许范围（最多提前 " + horizon + " 分钟）");
            }
            AgentXJobEntity job = scheduleService.createSchedule(toolContext, scheduledAt, task,
                    text(input.get("summary")), text(input.get("reason")));
            return "已设定定时任务（jobId=" + job.getJobId() + "），将在 "
                    + scheduledAt.format(HUMAN) + " 触发；到点后本会话会开启新一轮执行。";
        }
    }

    public static final class CancelScheduleTool extends AgentXTool {

        private final AgentXToolContext toolContext;
        private final AgentXScheduleService scheduleService;

        public CancelScheduleTool(AgentXToolContext context, AgentXScheduleService scheduleService) {
            super(Spec.write(CANCEL_SCHEDULE,
                    "取消一个尚未触发的定时任务；jobId 来自 schedule_task 的返回或 list_schedules。",
                    schema()), context);
            this.toolContext = context;
            this.scheduleService = scheduleService;
        }

        private static Map<String, Object> schema() {
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("jobId", Map.of("type", "string", "description", "定时任务 ID"));
            properties.put("reason", Map.of("type", "string", "description", "可选，取消原因"));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            schema.put("required", List.of("jobId"));
            return schema;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            String jobId = text(input.get("jobId"));
            if (jobId.isEmpty()) {
                throw new IllegalArgumentException("jobId 不能为空");
            }
            String reason = text(input.get("reason"));
            AgentXJobEntity job = scheduleService.cancelSchedule(jobId, toolContext.sessionId(),
                    reason.isEmpty() ? "模型取消" : reason);
            return "已取消定时任务（jobId=" + job.getJobId() + "）。";
        }
    }

    public static final class ListSchedulesTool extends AgentXTool {

        private final AgentXToolContext toolContext;
        private final AgentXScheduleService scheduleService;
        private final ObjectMapper objectMapper;

        public ListSchedulesTool(AgentXToolContext context, AgentXScheduleService scheduleService,
                                 ObjectMapper objectMapper) {
            super(Spec.readOnly(LIST_SCHEDULES,
                    "列出本会话尚未触发的定时任务（jobId、触发时间、任务说明）。",
                    Map.of("type", "object", "properties", Map.of())), context);
            this.toolContext = context;
            this.scheduleService = scheduleService;
            this.objectMapper = objectMapper;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            List<Map<String, Object>> views = scheduleService.scheduleViews(toolContext.sessionId());
            if (views.isEmpty()) {
                return "当前没有待触发的定时任务。";
            }
            try {
                return objectMapper.writeValueAsString(views);
            } catch (Exception e) {
                return "共 " + views.size() + " 个待触发的定时任务。";
            }
        }
    }

    /** 兼容 yyyy-MM-dd HH:mm:ss、ISO 本地时间与带偏移的 ISO 时间。 */
    static LocalDateTime parseWhen(String raw) {
        String text = raw.trim();
        try {
            return LocalDateTime.parse(text);
        } catch (Exception ignored) {
            // 继续尝试其他格式
        }
        try {
            return LocalDateTime.parse(text, HUMAN);
        } catch (Exception ignored) {
            // 继续尝试其他格式
        }
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault())
                    .toLocalDateTime();
        } catch (Exception ignored) {
            throw new IllegalArgumentException("无法解析时间: " + raw + "，请用 yyyy-MM-dd HH:mm:ss 格式");
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }
}
