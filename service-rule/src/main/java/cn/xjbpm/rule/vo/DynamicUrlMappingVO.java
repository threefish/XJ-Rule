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

import cn.xjbpm.rule.repository.entity.DynamicUrlMappingEntity;
import cn.xjbpm.rule.repository.enums.AuthType;
import cn.xjbpm.rule.repository.enums.MappingStatus;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * @author 黄川 huchuc@vip.qq.com
 * 动态URL映射视图对象
 */
@Data
public class DynamicUrlMappingVO {

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @NotBlank(message = "URL路径不能为空")
    private String urlPath;

    @NotBlank(message = "HTTP方法不能为空")
    private String httpMethod;

    @NotNull(message = "规则流KEY")
    private String ruleFlowKey;

    @NotNull(message = "是否异步响应")
    private Boolean async;


    @NotBlank(message = "处理器配置不能为空")
    private String handlerConfig;

    private MappingStatus status;

    private String description;

    /**
     * 认证方式：NONE / BASIC / CUSTOM。新建时必须显式选择，NONE 还需 allowPublic 与全局开关同时允许。
     */
    private AuthType authType;

    /**
     * 认证配置：BASIC 为 {@code username:password}，CUSTOM 为返回布尔值的脚本
     */
    private String authConfig;

    /**
     * 仅用于“新建/更新公开 URL”的显式确认，不落库
     */
    private Boolean allowPublic;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

    public static DynamicUrlMappingVO create(DynamicUrlMappingEntity entity) {
        if (entity == null) {
            return null;
        }
        DynamicUrlMappingVO vo = new DynamicUrlMappingVO();
        vo.setId(entity.getId());
        vo.setUrlPath(entity.getUrlPath());
        vo.setHttpMethod(entity.getHttpMethod());
        vo.setRuleFlowKey(entity.getRuleFlowKey());
        vo.setAsync(entity.getAsync());
        vo.setHandlerConfig(entity.getHandlerConfig());
        vo.setStatus(entity.getStatus());
        vo.setDescription(entity.getDescription());
        vo.setAuthType(entity.getAuthType());
        vo.setAuthConfig(entity.getAuthConfig());
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        return vo;
    }

    @Data
    public static class PageQuery {
        private String urlPath;
        private String httpMethod;
        private String ruleFlowKey;
        private MappingStatus status;
    }

}
