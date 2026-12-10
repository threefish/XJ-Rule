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
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * 记忆检索工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMemorySearchTool extends AgentXMemoryToolBase {

    public AgentXMemorySearchTool(AgentXToolContext context, AgentXMemoryService memoryService,
                                  ObjectMapper objectMapper) {
        super(Spec.readOnly("memory_search",
                "检索长期记忆。需要回忆用户偏好、历史结论或团队约定时调用。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "query", Map.of("type", "string", "description", "检索关键词"),
                                "scope", Map.of("type", "string",
                                        "enum", List.of("personal", "global", "all"),
                                        "description", "检索范围，默认 all"),
                                "limit", Map.of("type", "integer",
                                        "description", "返回条数，默认 5，最大 20")),
                        "required", List.of("query"))),
                context, memoryService, objectMapper);
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = requireUsername();
        String query = text(input, "query");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        List<AgentXMemoryItem> items = memoryService
                .search(username, query, text(input, "scope"), intArg(input, "limit", 5))
                .stream().map(AgentXMemoryItem::from).toList();
        return toJson(items);
    }
}
