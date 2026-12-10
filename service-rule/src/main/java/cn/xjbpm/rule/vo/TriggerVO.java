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

/**
 * 触发器视图对象
 */
package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.node.enums.FilterType;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.entity.TriggerEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * TriggerVO服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class TriggerVO {

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @NotBlank
    private String name;

    @NotNull
    private TriggerMode type;

    private String content;

    private FilterType filterType = FilterType.NONE;

    private String filterRule;

    private TriggerStatus status = TriggerStatus.ENABLED;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;

    /**
     * 绑定的规则流标识列表（用于保存时同步绑定关系）
     */
    private List<String> boundFlowKeys;

    /**
     * 绑定的规则流名称列表（用于展示）
     */
    private List<String> boundFlowNames;

    public static TriggerVO create(TriggerEntity entity) {
        if (entity == null) {
            return null;
        }
        TriggerVO vo = new TriggerVO();
        vo.setId(entity.getId());
        vo.setName(entity.getName());
        vo.setType(entity.getType());
        vo.setContent(entity.getContent());
        vo.setFilterType(entity.getFilterType());
        vo.setFilterRule(entity.getFilterRule());
        vo.setStatus(entity.getStatus());
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        return vo;
    }

    @Data
    public static class PageQuery {
        private String name;
        private TriggerMode type;
        private TriggerStatus status;
    }

}
