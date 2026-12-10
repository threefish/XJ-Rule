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
package cn.xjbpm.rule.agentx.tools.message;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.mcp.tool.MessageToolHandler;
import cn.xjbpm.rule.service.UserContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消息通道工具：注册项、只读标记与内部调用桥接。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXMessageToolCatalogTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void registersChannelToolsWithExplicitReadOnlyFlags() {
        Toolkit toolkit = toolkit(mock(MessageToolHandler.class));

        assertNotNull(toolkit.getTool("list_message_channels"), "缺少工具: list_message_channels");
        assertNotNull(toolkit.getTool("send_message"), "缺少工具: send_message");
        assertTrue(toolkit.getTool("list_message_channels").isReadOnly(),
                "查询通道只读，否则计划模式会被误拒");
        assertFalse(toolkit.getTool("send_message").isReadOnly(),
                "发送消息有外部副作用，不能标只读");
    }

    @Test
    void listBridgesOwnedChannelsFromHandler() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        MessageToolHandler handler = mock(MessageToolHandler.class);
        when(handler.listChannels(isNull(), anyMap()))
                .thenReturn(McpResponseConverter.success(Map.of("total", 1)));
        Toolkit toolkit = toolkit(handler);

        ToolResultBlock result = ((AgentXTool) toolkit.getTool("list_message_channels"))
                .callAsync(param("list_message_channels", Map.of()))
                .block();

        assertEquals(ToolResultState.SUCCESS, result.getState());
        assertTrue(text(result).contains("\"total\":1"), text(result));
        verify(handler).listChannels(isNull(), anyMap());
    }

    @Test
    void sendBridgesHandlerAndPassesInput() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        MessageToolHandler handler = mock(MessageToolHandler.class);
        when(handler.sendMessage(any(), any()))
                .thenReturn(McpResponseConverter.success(Map.of("success", true)));
        Toolkit toolkit = toolkit(handler);
        Map<String, Object> input = Map.of("channel", "研发群", "content", "构建完成");

        ToolResultBlock result = ((AgentXTool) toolkit.getTool("send_message"))
                .callAsync(param("send_message", input))
                .block();

        assertEquals(ToolResultState.SUCCESS, result.getState());
        assertTrue(text(result).contains("\"success\":true"), text(result));
        verify(handler).sendMessage(isNull(), anyMap());
    }

    @Test
    void handlerErrorSurfacesAsToolError() {
        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        MessageToolHandler handler = mock(MessageToolHandler.class);
        when(handler.sendMessage(any(), any()))
                .thenReturn(McpResponseConverter.error("通道 '研发群' 不存在"));
        Toolkit toolkit = toolkit(handler);

        ToolResultBlock result = ((AgentXTool) toolkit.getTool("send_message"))
                .callAsync(param("send_message", Map.of("channel", "研发群", "content", "x")))
                .block();

        assertEquals(ToolResultState.ERROR, result.getState());
        assertTrue(text(result).contains("TOOL_ERROR"), text(result));
        assertTrue(text(result).contains("通道 '研发群' 不存在"), text(result));
    }

    private static Toolkit toolkit(MessageToolHandler handler) {
        Toolkit toolkit = new Toolkit();
        new AgentXMessageToolCatalog(handler).register(toolkit, AgentXToolContext.capture("s1", "t1"));
        return toolkit;
    }

    private static ToolCallParam param(String name, Map<String, Object> input) {
        return ToolCallParam.builder()
                .toolUseBlock(new ToolUseBlock("call-1", name, input, "{}", null))
                .input(input)
                .build();
    }

    private static String text(ToolResultBlock block) {
        StringBuilder text = new StringBuilder();
        for (ContentBlock output : block.getOutput()) {
            if (output instanceof TextBlock textBlock) {
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }
}
