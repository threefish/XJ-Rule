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
package cn.xjbpm.rule.agentx.tools.platform;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;

import java.util.Map;
import java.util.function.BiFunction;

/**
 * 复用 MCP 工具处理器的调用桥。
 * <p>
 * 处理器以 {@code exchange == null} 表示内部可信调用（见 McpAuthorizer），调用方的身份、
 * 会话与计费归属由 {@code ToolExecutionContext} 注入，所以这里固定传 null，不伪造 MCP 上下文。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXMcpBridge {

    private AgentXMcpBridge() {
    }

    public static String call(BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler,
                              Map<String, Object> input) {
        McpSchema.CallToolResult result = handler.apply(null, input == null ? Map.of() : input);
        String text = extractText(result);
        if (Boolean.TRUE.equals(result.isError())) {
            throw new IllegalStateException(stripErrorPrefix(text));
        }
        return text;
    }

    private static String extractText(McpSchema.CallToolResult result) {
        if (result == null || result.content() == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent item) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(item.text());
            }
        }
        return text.toString();
    }

    /** 处理器错误统一以「错误: 」开头，桥接层去掉前缀，由 AgentXTool 补错误码。 */
    private static String stripErrorPrefix(String text) {
        String prefix = "错误: ";
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }
}
