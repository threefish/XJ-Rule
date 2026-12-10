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
package cn.xjbpm.rule.agentx.tools.skill;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 技能列表工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXListSkillsTool extends AgentXTool {

    private final AgentXSkillService skillService;
    private final ObjectMapper objectMapper;

    public AgentXListSkillsTool(AgentXToolContext context, AgentXSkillService skillService,
                                ObjectMapper objectMapper) {
        super(Spec.readOnly("list_skills",
                "列出可用技能。需要了解当前有哪些技能或查找技能名称时调用。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "scope", Map.of("type", "string",
                                        "enum", List.of("personal", "global", "all"),
                                        "description", "作用域，默认 all（个人覆盖全局）")))),
                context);
        this.skillService = skillService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = requireUsername();
        Object rawScope = input == null ? null : input.get("scope");
        try {
            return objectMapper.writeValueAsString(
                    skillService.list(username, rawScope == null ? null : rawScope.toString()));
        } catch (Exception e) {
            throw new IllegalStateException("技能列表序列化失败: " + e.getMessage(), e);
        }
    }

    private String requireUsername() {
        return UserContext.requireUsername();
    }
}
