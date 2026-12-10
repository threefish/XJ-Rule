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
package cn.xjbpm.rule.agentx.memory;

import cn.xjbpm.rule.constant.TimeFormats;

import cn.xjbpm.rule.repository.entity.AgentXMemoryEntity;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/**
 * 记忆对外视图：API 与工具结果共用，避免把向量字段带到响应里。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXMemoryItem(Long id, String scope, String ownerId, String key, String category,
                               String content, String importance, Integer accessCount,
                               @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
                               LocalDateTime updateTime) {

    public static AgentXMemoryItem from(AgentXMemoryEntity entity) {
        return new AgentXMemoryItem(entity.getId(), entity.getScope(), entity.getOwnerId(), entity.getKey(),
                entity.getCategory(), entity.getContent(), entity.getImportance(),
                entity.getAccessCount(), entity.getUpdateTime());
    }
}
