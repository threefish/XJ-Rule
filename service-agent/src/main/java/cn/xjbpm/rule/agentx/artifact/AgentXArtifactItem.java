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
package cn.xjbpm.rule.agentx.artifact;

import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * UI 与工具通道共用的产出视图；不暴露磁盘路径。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXArtifactItem(Long id, String sessionId, String turnId, String name,
                                 String mime, Long size, LocalDateTime createTime) {

    public static AgentXArtifactItem from(AgentXArtifactEntity entity) {
        return new AgentXArtifactItem(entity.getId(), entity.getSessionId(), entity.getTurnId(),
                entity.getName(), entity.getMime(), entity.getSize(), entity.getCreateTime());
    }

    /** 事件与工具结果使用的紧凑载荷。 */
    public Map<String, Object> toPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("artifactId", id);
        payload.put("turnId", turnId);
        payload.put("name", name);
        payload.put("mime", mime);
        payload.put("size", size);
        return payload;
    }
}
