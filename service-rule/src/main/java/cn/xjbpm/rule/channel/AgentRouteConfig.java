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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.common.utils.JsonUtils;
import lombok.Data;

/**
 * 智能助手路由的扩展配置，来自 {@code rule_message_route.agent_config}。
 * <p>
 * 群聊必须指定责任人：整群共享同一条转轮，而会话按 owner 隔离——不指定就会出现
 * 「第一个成员能开轮、第二个成员被判越权」，同一条群聊上下文两种结果。
 * 指定之后，这条转轮归责任人所有，群成员是以共享会话参与者的身份使用它。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class AgentRouteConfig {

    /**
     * 责任人平台账号；单聊不使用（发送者自己就是归属）
     */
    private String ownerId;

    /**
     * 容错解析：配置坏了不能把整条路由打死，按空配置继续走校验与提示。
     */
    public static AgentRouteConfig parse(String json) {
        if (json == null || json.isBlank()) {
            return new AgentRouteConfig();
        }
        try {
            AgentRouteConfig config = JsonUtils.json2Obj(json, AgentRouteConfig.class);
            return config == null ? new AgentRouteConfig() : config;
        } catch (Exception e) {
            return new AgentRouteConfig();
        }
    }

    public String ownerIdOrNull() {
        return ownerId == null || ownerId.isBlank() ? null : ownerId.trim();
    }
}
