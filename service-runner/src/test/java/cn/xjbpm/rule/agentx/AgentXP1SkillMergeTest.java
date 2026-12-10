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
package cn.xjbpm.rule.agentx;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 技能合并定案（计划选项 A）：全局目录为最低优先级，workspace {@code skills/} 同名覆盖。
 * <p>
 * 断言口径是模型实际收到的系统提示词，而不是仓库内部状态：只有「个人版描述」进入
 * {@code <available_skills>}，同名技能只出现一次。结论写入 {@code docs/agentx/skills.md}。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXP1SkillMergeTest {

    @TempDir
    Path workspace;

    @TempDir
    Path globalSkills;

    @Test
    void personalSameNameSkillOverridesGlobal() throws Exception {
        writeSkill(globalSkills.resolve("skill-demo"), "skill-demo", "全局版技能描述", "全局正文");
        writeSkill(workspace.resolve("skills").resolve("skill-demo"), "skill-demo", "个人版技能描述", "个人正文");
        writeSkill(workspace.resolve("skills").resolve("skill-extra"), "skill-extra", "个人额外技能描述", "额外正文");

        String prompt = runAndCapturePrompt();

        assertTrue(prompt.contains("<available_skills>"), prompt);
        assertTrue(prompt.contains("个人版技能描述"), prompt);
        assertFalse(prompt.contains("全局版技能描述"), "个人同名技能应覆盖全局: " + prompt);
        assertEquals(1, occurrences(prompt, "<name>skill-demo</name>"), "同名技能只应出现一次: " + prompt);
        assertTrue(prompt.contains("个人额外技能描述"), prompt);
    }

    @Test
    void globalSkillIsVisibleWithoutPersonalOverride() throws Exception {
        writeSkill(globalSkills.resolve("skill-global"), "skill-global", "全局技能描述", "全局正文");

        String prompt = runAndCapturePrompt();

        assertTrue(prompt.contains("全局技能描述"), prompt);
        assertTrue(prompt.contains("<name>skill-global</name>"), prompt);
    }

    private String runAndCapturePrompt() {
        CapturingModel model = new CapturingModel();
        HarnessAgent agent = HarnessAgent.builder()
                .name("agentx-skill-spike")
                .model(model)
                .toolkit(new Toolkit())
                .workspace(workspace)
                .projectGlobalSkillsDir(globalSkills)
                .stateStore(new InMemoryAgentStateStore())
                .disableMemoryTools()
                .disableMemoryHooks()
                .disableFilesystemTools()
                .disableShellTool()
                .disableWebTools()
                .disableCompaction()
                .build();
        try {
            Msg userMsg = Msg.builder().role(MsgRole.USER).textContent("hi").build();
            RuntimeContext runtime = RuntimeContext.builder()
                    .userId("skill-spike-user")
                    .sessionId("skill-spike-session")
                    .build();
            agent.streamEvents(userMsg, runtime)
                    .collectList()
                    .block(Duration.ofSeconds(60));
        } finally {
            agent.close();
        }
        return allText(model.received());
    }

    private void writeSkill(Path dir, String name, String description, String body) throws Exception {
        Files.createDirectories(dir);
        String markdown = "---\nname: " + name + "\ndescription: " + description + "\n---\n\n" + body + "\n";
        Files.writeString(dir.resolve("SKILL.md"), markdown, StandardCharsets.UTF_8);
    }

    private String allText(List<List<Msg>> calls) {
        StringBuilder text = new StringBuilder();
        for (List<Msg> call : calls) {
            for (Msg msg : call) {
                if (msg.getContent() == null) {
                    continue;
                }
                for (ContentBlock block : msg.getContent()) {
                    if (block instanceof TextBlock textBlock) {
                        text.append(textBlock.getText()).append('\n');
                    }
                }
            }
        }
        return text.toString();
    }

    private int occurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }

    static final class CapturingModel extends ChatModelBase {

        private final List<List<Msg>> received = new CopyOnWriteArrayList<>();

        List<List<Msg>> received() {
            return received;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools,
                                              GenerateOptions options) {
            received.add(List.copyOf(messages));
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("ok").build()))
                    .usage(new ChatUsage(1, 1, 0.001))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "fake-skill-model";
        }
    }
}
