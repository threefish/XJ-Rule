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
package cn.xjbpm.rule.agentx.memory;

import cn.xjbpm.rule.repository.entity.AgentXMemoryEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 把与本轮问题相关的记忆拼进系统提示词。
 * <p>
 * 注入失败绝不影响对话：任何异常都按「本轮无记忆」降级，并在日志里留下原因。
 * 记忆是辅助信息，提示词里必须声明与工具结果冲突时以工具结果为准。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXMemoryInjector {

    private static final int TOP_K = 8;
    private static final int BUDGET_CHARS = 1200;

    private final AgentXMemoryService memoryService;

    public String buildSection(String userId, String query) {
        if (userId == null || userId.isBlank() || query == null || query.isBlank()) {
            return "";
        }
        try {
            List<AgentXMemoryEntity> memories = memoryService.forInjection(userId, query, TOP_K, BUDGET_CHARS);
            if (memories.isEmpty()) {
                return "";
            }
            StringBuilder builder = new StringBuilder("\n\n已知记忆（历史会话沉淀，仅供参考；与工具结果冲突时以工具结果为准）：\n");
            for (AgentXMemoryEntity memory : memories) {
                builder.append("- ").append(memory.getContent())
                        .append("（")
                        .append(AgentXMemoryEntity.SCOPE_PERSONAL.equals(memory.getScope()) ? "个人" : "全局")
                        .append('/').append(memory.getCategory())
                        .append("）\n");
            }
            return builder.toString();
        } catch (Exception e) {
            log.warn("AgentX 记忆注入失败，本轮跳过: userId={}, reason={}", userId, e.getMessage());
            return "";
        }
    }
}
