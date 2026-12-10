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
package cn.xjbpm.rule.agentx.kernel;

import java.util.List;

/**
 * 本轮上下文选择。
 * <p>
 * 空列表表示不额外收窄（沿用角色默认授权）；非空表示白名单，只暴露所选技能/插件/MCP/站点。
 * 选择性收窄只作用于工具面，不改变数据归属：站点、会话等仍按当前用户强制校验。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record AgentXSelection(List<String> skills, List<String> pluginKeys,
                              List<String> mcpServerKeys, List<String> siteKeys) {

    public AgentXSelection {
        skills = normalize(skills);
        pluginKeys = normalize(pluginKeys);
        mcpServerKeys = normalize(mcpServerKeys);
        siteKeys = normalize(siteKeys);
    }

    public static AgentXSelection empty() {
        return new AgentXSelection(List.of(), List.of(), List.of(), List.of());
    }

    public boolean hasSkills() {
        return !skills.isEmpty();
    }

    public boolean allowsSkill(String name) {
        return skills.isEmpty() || skills.contains(name);
    }

    public boolean allowsPlugin(String pluginKey) {
        return pluginKeys.isEmpty() || pluginKeys.contains(pluginKey);
    }

    public boolean allowsMcpServer(String serverKey) {
        return mcpServerKeys.isEmpty() || mcpServerKeys.contains(serverKey);
    }

    public boolean allowsSite(String siteKey) {
        return siteKeys.isEmpty() || siteKeys.contains(siteKey);
    }

    /** 是否有任何收窄条件；全空时返回 false。 */
    public boolean isUnrestricted() {
        return skills.isEmpty() && pluginKeys.isEmpty()
                && mcpServerKeys.isEmpty() && siteKeys.isEmpty();
    }

    private static List<String> normalize(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }
}
