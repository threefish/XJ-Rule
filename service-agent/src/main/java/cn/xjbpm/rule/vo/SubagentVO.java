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

import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 子智能体定义视图对象。
 * <p>
 * 接口层统一使用工具名清单（{@code List<String>}）；数据库列是逗号分隔文本，由服务层转换。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class SubagentVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        /** 声明名（agent_id）；创建后不可修改 */
        private String agentKey;

        @NotBlank(message = Messages.NAME_REQUIRED)
        @Size(max = 128, message = Messages.NAME_TOO_LONG)
        private String name;

        @NotBlank(message = "说明不能为空：父代理依赖这句话判断何时委派")
        @Size(max = 1000, message = "说明过长")
        private String description;

        @NotBlank(message = "系统提示词不能为空")
        private String body;

        /** 可操作的工具与插件（工具名清单），至少 1 个 */
        private List<String> toolScope;

        private Boolean allowWrite = false;

        private Integer maxTurns = 8;

        private Boolean enabled = true;

        private Integer sortOrder = 0;
    }

    @Data
    public static class ListItem {

        /** 仅用于分页查询：模糊匹配标识 / 名称 / 说明 */
        private String keyword;

        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String agentKey;

        private String name;

        private String description;

        private Integer toolCount;

        private Boolean allowWrite;

        private Integer maxTurns;

        private Boolean enabled;

        private Boolean builtin;

        private Integer sortOrder;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(SubagentDefinitionEntity entity, int toolCount) {
            if (entity == null) {
                return null;
            }
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setAgentKey(entity.getAgentKey());
            item.setName(entity.getName());
            item.setDescription(entity.getDescription());
            item.setToolCount(toolCount);
            item.setAllowWrite(entity.getAllowWrite());
            item.setMaxTurns(entity.getMaxTurns());
            item.setEnabled(entity.getEnabled());
            item.setBuiltin(entity.getBuiltin());
            item.setSortOrder(entity.getSortOrder());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String agentKey;

        private String name;

        private String description;

        private String body;

        private List<String> toolScope;

        private Boolean allowWrite;

        private Integer maxTurns;

        private Boolean enabled;

        private Boolean builtin;

        private Integer sortOrder;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private Boolean enabled;
    }
}
