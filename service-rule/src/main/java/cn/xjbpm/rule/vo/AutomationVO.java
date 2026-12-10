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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.constant.Messages;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 自动化任务视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AutomationVO {

    @Data
    public static class SaveRequest {
        private Long id;

        @NotBlank(message = Messages.NAME_REQUIRED)
        @Size(max = 200, message = "名称不能超过 200 字符")
        private String name;

        @NotBlank(message = "提示词不能为空")
        @Size(max = 10000, message = "提示词不能超过 10000 字符")
        private String promptText;

        @NotBlank(message = "模型不能为空")
        private String model;

        private Long providerId;

        private String attachmentIds;

        /**
         * 启用的技能标识（AgentX skillKey），逗号分隔
         */
        private String skillKeys;

        @NotBlank(message = "调度类型不能为空")
        @Pattern(regexp = "^(DAILY|WEEKLY|MONTHLY|CUSTOM)$", message = "调度类型必须是 DAILY/WEEKLY/MONTHLY/CUSTOM")
        private String scheduleType;

        @NotBlank(message = "调度时间不能为空")
        @Pattern(regexp = "^([01]\\d|2[0-3]):[0-5]\\d$", message = "调度时间格式必须为 HH:mm")
        private String scheduleTime;

        private String weekDays;

        @Min(value = 1, message = "每月日期必须为 1-31")
        @Max(value = 31, message = "每月日期必须为 1-31")
        private Integer dayOfMonth;

        private String cronExpression;

        @NotBlank(message = "时区不能为空")
        private String timeZone;

        private Boolean expiryEnabled = false;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime expiresAt;

        @NotBlank(message = "输出模式不能为空")
        @Pattern(regexp = "^(INDEPENDENT|MERGED)$", message = "输出模式必须是 INDEPENDENT/MERGED")
        private String outputMode;

        private String sessionId;

        private Boolean unattended = true;

        private Integer version;
    }

    @Data
    public static class ListItem {
        private Long id;
        private String name;
        /**
         * 创建者用户名，执行时以该用户身份运行
         */
        private String ownerId;
        private String scheduleDescription;
        private String model;
        private String status;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastRunAt;
        private String lastRunStatus;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime nextFireTime;
        private Integer version;
    }

    @Data
    public static class Detail {
        private Long id;
        private String name;
        private String ownerId;
        private String promptText;
        private String model;
        private Long providerId;
        private String attachmentIds;
        private String skillKeys;
        private String scheduleType;
        private String scheduleTime;
        private String weekDays;
        private Integer dayOfMonth;
        private String cronExpression;
        private String timeZone;
        private Boolean expiryEnabled;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime expiresAt;
        private String outputMode;
        private String sessionId;
        private Boolean unattended;
        private Boolean enabled;
        private Integer version;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createdAt;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updatedAt;
    }

    @Data
    public static class RunVO {
        private Long id;
        private Long automationId;
        private String sessionId;
        private String triggerType;
        private String status;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime startedAt;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime finishedAt;
        private String errorMsg;
        private Integer iterations;
    }
}
