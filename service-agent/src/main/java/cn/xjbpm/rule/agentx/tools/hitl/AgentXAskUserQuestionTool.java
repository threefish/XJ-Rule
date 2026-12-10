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

import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.ToolSuspendException;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 向用户提问的外部工具：模型调用后本轮挂起，用户回答通过恢复消息以 ToolResultBlock 回填。
 * <p>
 * 只读声明保证计划模式下也可用；执行体不会在本进程运行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXAskUserQuestionTool extends ToolBase {

    public static final String NAME = "ask_user_question";

    public AgentXAskUserQuestionTool() {
        super(toolBuilder());
    }

    private static ToolBase.Builder toolBuilder() {
        Map<String, Object> itemProperties = new LinkedHashMap<>();
        itemProperties.put("question", Map.of("type", "string",
                "description", "要向用户确认或补充的问题，一句话说清楚需要用户决定什么"));
        itemProperties.put("header", Map.of("type", "string",
                "description", "不超过 12 字的短标签，显示在面板标题处"));
        itemProperties.put("options", Map.of("type", "array",
                "items", Map.of("type", "string"),
                "description", "可选，供用户快速选择的互斥候选答案"));
        itemProperties.put("multiSelect", Map.of("type", "boolean",
                "description", "是否允许多选，默认 false"));
        itemProperties.put("allowFreeText", Map.of("type", "boolean",
                "description", "是否允许用户自由输入，默认 true"));
        Map<String, Object> questionItem = new LinkedHashMap<>();
        questionItem.put("type", "object");
        questionItem.put("properties", itemProperties);
        questionItem.put("required", List.of("question"));

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("questions", Map.of("type", "array",
                "items", questionItem,
                "minItems", 1,
                "maxItems", 5,
                "description", "本轮要问的所有问题，按展示顺序排列"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("questions"));
        return ToolBase.builder()
                .name(NAME)
                .description("向用户提出需要确认或补充信息的问题，本轮会暂停等待回答。"
                        + "一次调用最多 5 个问题：需要用户拍板的多个点必须全部放进 questions 数组，"
                        + "用户在同一个面板逐题作答后一次性提交；不要把多个问题拆成多次调用。")
                .inputSchema(schema)
                .readOnly(true)
                .concurrencySafe(true)
                .externalTool(true);
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.error(new ToolSuspendException());
    }
}
