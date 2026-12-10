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

import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.validator.constraints.Length;

import java.time.LocalDateTime;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/12/4
 */
public class AuthoriztionVO {

    @Data
    public static class SaveRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        @NotBlank
        @Length(max = 20, min = 1)
        private String name;
        @NotBlank
        @Length(max = 20, min = 1)
        private String description;
        @NotBlank
        private String authoriztion;
        /**
         * 是否允许该 Key 连接 MCP Server，默认关闭
         */
        private Boolean mcpEnabled;
    }

    @Data
    public static class PageQuery {
        private String apiKey;
    }

    /**
     * 列表项：apiKey 哈希属于敏感字段，不出现在响应里
     */
    @Data
    public static class PageItem {
        private Long id;
        private String name;
        private String description;
        private Boolean enabled;
        private Boolean mcpEnabled;
        private String authoriztion;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;
        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static PageItem fromEntity(AuthoriztionEntity entity) {
            PageItem item = new PageItem();
            item.setId(entity.getId());
            item.setName(entity.getName());
            item.setDescription(entity.getDescription());
            item.setEnabled(entity.getEnabled());
            item.setMcpEnabled(Boolean.TRUE.equals(entity.getMcpEnabled()));
            item.setAuthoriztion(entity.getAuthoriztion());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    /**
     * 保存结果：apiKey 明文只在新建或重置时返回一次，之后数据库只有哈希
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SaveResult {
        private boolean success;
        private Long id;
        private String apiKey;
    }
}