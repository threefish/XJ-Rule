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
package cn.xjbpm.rule.agentx.tools.memory;

import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryItem;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 记忆保存工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMemorySaveTool extends AgentXMemoryToolBase {

    public AgentXMemorySaveTool(AgentXToolContext context, AgentXMemoryService memoryService,
                                ObjectMapper objectMapper) {
        super(Spec.write("memory_save",
                "保存一条长期记忆。scope=global 仅管理员可用；同作用域同 key 会覆盖。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "key", Map.of("type", "string", "description", "记忆标识，同 key 覆盖，最长 100 字"),
                                "content", Map.of("type", "string", "description", "记忆内容，最长 1000 字"),
                                "scope", Map.of("type", "string",
                                        "enum", List.of("personal", "global"),
                                        "description", "作用域，默认 personal"),
                                "category", Map.of("type", "string", "description", "分类，如 preference/fact，默认 general"),
                                "importance", Map.of("type", "string",
                                        "enum", List.of("high", "medium", "low"),
                                        "description", "重要度，默认 medium")),
                        "required", List.of("key", "content"))),
                context, memoryService, objectMapper);
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = requireUsername();
        AgentXMemoryItem item = AgentXMemoryItem.from(memoryService.save(username, UserContext.isAdmin(),
                text(input, "scope"), text(input, "key"), text(input, "content"),
                text(input, "category"), text(input, "importance")));
        return toJson(item);
    }
}
