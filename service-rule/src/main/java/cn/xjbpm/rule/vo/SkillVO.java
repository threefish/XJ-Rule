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

import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class SkillVO {

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String skillKey;

        @NotBlank
        private String name;

        private String description;

        private String content;

        private String icon;

        private String category;

        private Integer sortOrder = 0;

        private Boolean enabled = true;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String skillKey;

        private String name;

        private String description;

        private String icon;

        private String category;

        private Integer sortOrder;

        private Boolean enabled;

        private Boolean builtin;

        /**
         * 技能归属用户；内置技能为 null（全员共享）
         */
        private String ownerId;

        /**
         * 归属用户显示名，用户已删除时回落为用户名
         */
        private String ownerDisplayName;

        /**
         * 是否有系统默认内容（代码基线文件），决定管理页能否「重置为默认」
         */
        private Boolean hasBaseline;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(SkillEntity entity) {
            if (entity == null) return null;
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setSkillKey(entity.getSkillKey());
            item.setName(entity.getName());
            item.setDescription(entity.getDescription());
            item.setIcon(entity.getIcon());
            item.setCategory(entity.getCategory());
            item.setSortOrder(entity.getSortOrder());
            item.setEnabled(entity.getEnabled());
            item.setBuiltin(entity.getBuiltin());
            item.setOwnerId(entity.getOwnerId());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String skillKey;

        private String name;

        private String description;

        private String content;

        private String icon;

        private String category;

        private Integer sortOrder;

        private Boolean enabled;

        private Boolean builtin;

        private String ownerId;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(SkillEntity entity) {
            if (entity == null) return null;
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setSkillKey(entity.getSkillKey());
            detail.setName(entity.getName());
            detail.setDescription(entity.getDescription());
            detail.setContent(entity.getContent());
            detail.setIcon(entity.getIcon());
            detail.setCategory(entity.getCategory());
            detail.setSortOrder(entity.getSortOrder());
            detail.setEnabled(entity.getEnabled());
            detail.setBuiltin(entity.getBuiltin());
            detail.setOwnerId(entity.getOwnerId());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private Boolean enabled;
    }

    @Data
    public static class BatchIdsRequest {
        private List<Long> ids;
    }
}
