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
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 记忆删除工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class AgentXMemoryDeleteTool extends AgentXMemoryToolBase {

    public AgentXMemoryDeleteTool(AgentXToolContext context, AgentXMemoryService memoryService,
                                  ObjectMapper objectMapper) {
        super(Spec.write("memory_delete",
                "按 id 删除一条记忆。个人记忆只能删自己的，全局记忆仅管理员可删。",
                Map.of("type", "object",
                        "properties", Map.of(
                                "id", Map.of("type", "integer", "description", "记忆 id，来自 memory_search/memory_list")),
                        "required", List.of("id"))),
                context, memoryService, objectMapper);
    }

    @Override
    protected String execute(Map<String, Object> input) {
        String username = requireUsername();
        Object rawId = input == null ? null : input.get("id");
        if (rawId == null) {
            throw new IllegalArgumentException("id 不能为空");
        }
        long id;
        try {
            id = rawId instanceof Number number ? number.longValue() : Long.parseLong(rawId.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("id 必须是整数");
        }
        memoryService.delete(username, UserContext.isAdmin(), id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("id", id);
        return toJson(result);
    }
}
