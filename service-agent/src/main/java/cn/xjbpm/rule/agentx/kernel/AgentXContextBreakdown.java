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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.common.utils.TokenEstimator;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.HintBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ToolSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上下文占用分项。
 * <p>
 * LLM 只返回总 prompt_tokens，不提供按段明细；这里在真正发请求前按字符估算各段，再用真实
 * 总量校准：估算不足时差额计入「其他」（图片、消息包装、缓存等无法归类部分），估算超出时
 * 按比例缩小，保证分项之和与计量条总量一致。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class AgentXContextBreakdown {

    private static final String SKILLS_HEADER = "## Available Skills";
    private static final String SKILLS_OPEN = "<available_skills>";
    private static final String SKILLS_CLOSE = "</available_skills>";
    private static final String SKILL_ENTRY_TAG = "<skill>";
    private static final ObjectMapper JSON = new ObjectMapper();

    private AgentXContextBreakdown() {
    }

    /** 发请求前的本地估算；skillCount 单独用于展示「Skill（N 个）」。 */
    public record Estimate(int system, int tools, int skills, int messages, int skillCount) {

        public int total() {
            return system + tools + skills + messages;
        }

        /** 按真实 inputTokens 校准；actualInput <= 0 表示没有真实用量，原样返回估算。 */
        public Map<String, Object> toBreakdown(int actualInput) {
            if (actualInput <= 0 || total() <= 0) {
                return view(system, tools, skills, messages, 0);
            }
            if (total() <= actualInput) {
                return view(system, tools, skills, messages, actualInput - total());
            }
            int[] raw = {system, tools, skills, messages};
            int[] scaled = new int[raw.length];
            int largest = 0;
            for (int i = 0; i < raw.length; i++) {
                scaled[i] = (int) Math.round(raw[i] * (double) actualInput / total());
                if (raw[i] > raw[largest]) {
                    largest = i;
                }
            }
            int assigned = 0;
            for (int value : scaled) {
                assigned += value;
            }
            scaled[largest] += actualInput - assigned;
            return view(scaled[0], scaled[1], scaled[2], scaled[3], 0);
        }

        private static Map<String, Object> view(int system, int tools, int skills, int messages, int other) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("system", system);
            view.put("tools", tools);
            view.put("skills", skills);
            view.put("messages", messages);
            view.put("other", other);
            return view;
        }
    }

    /**
     * 估算一次模型请求的组成：system 消息（剔除技能段）、工具 schema、技能段、其余消息。
     */
    public static Estimate analyze(List<Msg> messages, List<ToolSchema> tools) {
        StringBuilder systemText = new StringBuilder();
        int messageTokens = 0;
        if (messages != null) {
            for (Msg msg : messages) {
                if (msg == null) {
                    continue;
                }
                String text = textOf(msg.getContent());
                if (msg.getRole() == MsgRole.SYSTEM) {
                    systemText.append(text).append('\n');
                } else {
                    messageTokens += TokenEstimator.estimate(text);
                }
            }
        }
        String fullSystem = systemText.toString();
        String skillSection = skillSection(fullSystem);
        String systemWithoutSkills = skillSection.isEmpty()
                ? fullSystem : fullSystem.replace(skillSection, "");
        return new Estimate(
                TokenEstimator.estimate(systemWithoutSkills),
                estimateTools(tools),
                TokenEstimator.estimate(skillSection),
                messageTokens,
                countSkills(skillSection));
    }

    /** 框架把技能目录渲染在 "## Available Skills" 段内，整段归入 Skill 分项。 */
    private static String skillSection(String systemText) {
        int close = systemText.indexOf(SKILLS_CLOSE);
        if (close < 0) {
            return "";
        }
        int start = systemText.lastIndexOf(SKILLS_HEADER, close);
        if (start < 0) {
            start = systemText.lastIndexOf(SKILLS_OPEN, close);
        }
        if (start < 0) {
            return "";
        }
        return systemText.substring(start, close + SKILLS_CLOSE.length());
    }

    private static int estimateTools(List<ToolSchema> tools) {
        if (tools == null || tools.isEmpty()) {
            return 0;
        }
        StringBuilder text = new StringBuilder();
        for (ToolSchema tool : tools) {
            if (tool == null) {
                continue;
            }
            text.append(tool.getName()).append('\n')
                    .append(tool.getDescription() == null ? "" : tool.getDescription()).append('\n')
                    .append(json(tool.getParameters())).append('\n')
                    .append(json(tool.getOutputSchema())).append('\n');
        }
        return TokenEstimator.estimate(text.toString());
    }

    private static String textOf(List<ContentBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : blocks) {
            String part = textOf(block);
            if (part != null && !part.isEmpty()) {
                text.append(part).append('\n');
            }
        }
        return text.toString();
    }

    private static String textOf(ContentBlock block) {
        if (block instanceof TextBlock text) {
            return text.getText();
        }
        if (block instanceof ThinkingBlock thinking) {
            return thinking.getThinking();
        }
        if (block instanceof HintBlock hint) {
            return hint.getHint();
        }
        if (block instanceof ToolUseBlock tool) {
            return tool.getName() + " " + json(tool.getInput());
        }
        if (block instanceof ToolResultBlock result) {
            return textOf(result.getOutput());
        }
        // 图片/音视频等无法按文本估算，校准阶段自然落入「其他」
        return null;
    }

    private static String json(Object value) {
        if (value == null) {
            return "";
        }
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    /** 只数列表内的 <skill> 元素：段头示例里也含 <skill-id>，不能直接全文匹配。 */
    private static int countSkills(String section) {
        int open = section.indexOf(SKILLS_OPEN);
        int close = section.indexOf(SKILLS_CLOSE);
        String listing = open >= 0 && close > open
                ? section.substring(open + SKILLS_OPEN.length(), close) : section;
        int count = 0;
        int index = 0;
        while (!listing.isEmpty() && (index = listing.indexOf(SKILL_ENTRY_TAG, index)) >= 0) {
            count++;
            index += SKILL_ENTRY_TAG.length();
        }
        return count;
    }
}
