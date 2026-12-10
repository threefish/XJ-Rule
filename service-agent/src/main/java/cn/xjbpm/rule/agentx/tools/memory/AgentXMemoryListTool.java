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
 * 记忆列表工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMemoryListTool extends AgentXMemoryToolBase {

    public AgentXMemoryListTool(AgentXToolContext context, AgentXMemoryService memoryService,
                                ObjectMapper objectMapper) {
        super(Spec.readOnly("memory_list",
                "浏览已有记忆条目。用户问「你记得什么」或需要盘点记忆时调用。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "scope", Map.of("type", "string",
                                        "enum", List.of("personal", "global", "all"),
                                        "description", "作用域，默认 all"),
                                "keyword", Map.of("type", "string", "description", "可选关键词过滤"),
                                "limit", Map.of("type", "integer",
                                        "description", "返回条数，默认 20，最大 50")))),
                context, memoryService, objectMapper);
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = requireUsername();
        List<AgentXMemoryItem> items = memoryService
                .list(username, text(input, "scope"), text(input, "keyword"), intArg(input, "limit", 20))
                .stream().map(AgentXMemoryItem::from).toList();
        return toJson(items);
    }
}
