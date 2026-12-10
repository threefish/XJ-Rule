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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 主智能体配置视图对象。
 * <p>
 * 只包含管理端可维护的提示词区段；工具范围、权限与轮次不属于主智能体配置。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class MainAgentVO {

    @Data
    public static class Save {

        /** null=新建；非空=更新对应主智能体 */
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank(message = Messages.NAME_REQUIRED)
        @Size(max = 128, message = Messages.NAME_TOO_LONG)
        private String name;

        @NotBlank(message = "身份描述不能为空")
        @Size(max = 4000, message = "身份描述过长")
        private String identity;

        @NotBlank(message = "业务规则不能为空")
        @Size(max = 20000, message = "业务规则过长")
        private String businessRules;

        @NotBlank(message = "子智能体委派策略不能为空")
        @Size(max = 20000, message = "子智能体委派策略过长")
        private String delegationStrategy;
    }

    @Data
    public static class Detail {

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String identity;

        private String businessRules;

        private String delegationStrategy;

        private Boolean builtin = false;

        private Boolean enabled = true;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;
    }

    /** 列表项：管理页卡片与对话页切换器共用，不携带长提示词。 */
    @Data
    public static class ListItem {

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        /** 身份描述，用于卡片说明与切换器悬浮提示 */
        private String description;

        private Boolean builtin;

        private Boolean enabled;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;
    }

    @Data
    public static class IdRequest {

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
    }

    @Data
    public static class ToggleRequest {

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private boolean enabled;
    }
}
