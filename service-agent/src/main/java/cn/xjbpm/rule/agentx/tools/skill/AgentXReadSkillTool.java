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
import cn.xjbpm.rule.agentx.skill.AgentXSkillContent;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能内容读取工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXReadSkillTool extends AgentXTool {

    private static final int MAX_CONTENT_CHARS = 20_000;

    private final AgentXSkillService skillService;
    private final ObjectMapper objectMapper;

    public AgentXReadSkillTool(AgentXToolContext context, AgentXSkillService skillService,
                               ObjectMapper objectMapper) {
        super(Spec.readOnly("read_skill",
                "读取技能正文或参考资料。先用 list_skills 查名称；file 缺省读 SKILL.md。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "name", Map.of("type", "string", "description", "技能名称"),
                                "scope", Map.of("type", "string",
                                        "enum", List.of("personal", "global", "all"),
                                        "description", "作用域，默认 all（个人优先）"),
                                "file", Map.of("type", "string",
                                        "description", "相对技能目录的文件路径，缺省 SKILL.md")),
                        "required", List.of("name"))),
                context);
        this.skillService = skillService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = UserContext.requireUsername();
        String name = str(input, "name");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name 不能为空");
        }
        String requestedFile = str(input, "file");
        AgentXSkillContent content = skillService.read(username, str(input, "scope"), name, requestedFile);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", content.name());
        result.put("description", content.description());
        result.put("scope", content.scope());
        result.put("file", content.file());
        String text = content.content();
        if (text.length() > MAX_CONTENT_CHARS) {
            result.put("content", text.substring(0, MAX_CONTENT_CHARS));
            result.put("truncated", true);
            result.put("totalChars", text.length());
        } else {
            result.put("content", text);
        }
        try {
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            throw new IllegalStateException("技能内容序列化失败: " + e.getMessage(), e);
        }
    }

    private String str(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        return value == null ? null : value.toString();
    }
}
