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
package cn.xjbpm.rule.agentx.tools.hitl;

import io.agentscope.core.tool.ToolSuspendException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 提问工具必须是外部工具且标只读，否则计划模式下不可用、也不会挂起等待回答。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXAskUserQuestionToolTest {

    @Test
    void metadataMatchesExternalQuestionSemantics() {
        AgentXAskUserQuestionTool tool = new AgentXAskUserQuestionTool();

        assertEquals("ask_user_question", tool.getName());
        assertTrue(tool.isReadOnly());
        assertTrue(tool.isConcurrencySafe());
        assertTrue(tool.isExternalTool());
    }

    @Test
    void directInvocationSignalsSuspension() {
        AgentXAskUserQuestionTool tool = new AgentXAskUserQuestionTool();

        assertThrows(ToolSuspendException.class, () -> tool.callAsync(null).block());
    }
}
