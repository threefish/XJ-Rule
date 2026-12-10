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

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.memory.AgentXMemoryService;
import cn.xjbpm.rule.service.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * 记忆工具的公共部分：参数取值、登录用户与 JSON 输出。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
abstract class AgentXMemoryToolBase extends AgentXTool {

    protected final AgentXMemoryService memoryService;
    protected final ObjectMapper objectMapper;

    protected AgentXMemoryToolBase(Spec spec, AgentXToolContext context,
                                   AgentXMemoryService memoryService, ObjectMapper objectMapper) {
        super(spec, context);
        this.memoryService = memoryService;
        this.objectMapper = objectMapper;
    }

    protected String requireUsername() {
        return UserContext.requireUsername();
    }

    protected String text(Map<String, Object> input, String key) {
        Object value = input == null ? null : input.get(key);
        return value == null ? null : value.toString();
    }

    protected int intArg(Map<String, Object> input, String key, int defaultValue) {
        Object value = input == null ? null : input.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(value.toString().trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    protected String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("结果序列化失败: " + e.getMessage(), e);
        }
    }
}
