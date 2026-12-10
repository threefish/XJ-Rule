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
package cn.xjbpm.rule.agentx.skill;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 技能全局/个人作用域：同名覆盖、个人隔离、全局写权限与路径穿越拦截。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSkillServiceTest {

    @TempDir
    Path root;

    private AgentXSkillService service;
    private AgentXProperties properties;
    private Path globalDir;
    private Path aliceWorkspace;
    private Path bobWorkspace;

    @BeforeEach
    void setUp() {
        globalDir = root.resolve("global-skills");
        aliceWorkspace = root.resolve("alice");
        bobWorkspace = root.resolve("bob");
        AgentXBeans beans = mock(AgentXBeans.class);
        when(beans.globalSkillsDir()).thenReturn(globalDir);
        when(beans.userWorkspace("alice")).thenReturn(aliceWorkspace);
        when(beans.userWorkspace("bob")).thenReturn(bobWorkspace);
        properties = new AgentXProperties();
        service = new AgentXSkillService(beans, properties, new ObjectMapper());
    }

    @Test
    void descriptionIsTruncatedToConfiguredLimit() {
        properties.setSkillDescriptionMax(5);

        AgentXSkillItem item = service.save("alice", false, "personal", "limit-skill", "123456789", "正文");

        assertEquals("12345", item.description());
        assertEquals("12345", service.read("alice", "personal", "limit-skill", null).description());
    }

    @Test
    void personalSkillIsIsolatedPerOwner() {
        service.save("alice", false, "personal", "report-demo", "个人报表技能", "只对 alice 可见");

        List<AgentXSkillItem> aliceItems = service.list("alice", "personal");
        assertEquals(1, aliceItems.size());
        assertEquals("report-demo", aliceItems.get(0).name());
        assertTrue(aliceItems.get(0).files().isEmpty(), "SKILL.md 本身不计入资料文件");

        assertEquals(0, service.list("bob", "personal").size());
        AgentXSkillContent content = service.read("alice", "personal", "report-demo", null);
        assertEquals("PERSONAL", content.scope());
        assertTrue(content.content().contains("只对 alice 可见"));
    }

    @Test
    void personalOverridesGlobalByName() {
        service.save("admin", true, "global", "shared-skill", "全局描述", "全局正文");
        service.save("alice", false, "personal", "shared-skill", "个人描述", "个人正文");

        List<AgentXSkillItem> merged = service.list("alice", "all");
        assertEquals(1, merged.size(), "同名技能合并后只应保留一份");
        assertEquals("个人描述", merged.get(0).description());
        assertTrue(service.read("alice", "all", "shared-skill", null).content().contains("个人正文"));
        assertTrue(service.read("bob", "all", "shared-skill", null).content().contains("全局正文"));
        assertEquals(1, service.list("admin", "global").size());
        List<AgentXSkillItem> globalOnly = service.list("alice", "global");
        assertEquals(1, globalOnly.size());
        assertEquals("全局描述", globalOnly.get(0).description(), "个人同名技能不应覆盖全局列表");
    }

    @Test
    void globalWriteRequiresAdmin() {
        AgentXException createError = assertThrows(AgentXException.class,
                () -> service.save("alice", false, "global", "shared-skill", "描述", "正文"));
        assertEquals(AgentXException.CODE_FORBIDDEN, createError.getCode());

        service.save("admin", true, "global", "shared-skill", "描述", "正文");
        AgentXException deleteError = assertThrows(AgentXException.class,
                () -> service.delete("alice", false, "global", "shared-skill"));
        assertEquals(AgentXException.CODE_FORBIDDEN, deleteError.getCode());
        assertEquals(1, service.list("alice", "global").size(), "管理员维护的全局技能对普通用户可读");
    }

    @Test
    void deleteRemovesDirectory() {
        service.save("alice", false, "personal", "temp-skill", "临时技能", "正文");
        service.delete("alice", false, "personal", "temp-skill");
        assertEquals(0, service.list("alice", "personal").size());
        assertFalse(Files.exists(aliceWorkspace.resolve("skills").resolve("temp-skill")));
    }

    @Test
    void pathTraversalIsRejected() throws Exception {
        service.save("alice", false, "personal", "safe-skill", "描述", "正文");
        Files.createDirectories(aliceWorkspace.resolve("skills").resolve("safe-skill"));
        Files.writeString(aliceWorkspace.resolve("secret.txt"), "不该被读到", StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class,
                () -> service.read("alice", "personal", "safe-skill", "../secret.txt"));
        assertThrows(IllegalArgumentException.class,
                () -> service.read("alice", "personal", "../bob/skills", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.save("alice", false, "personal", "../escape", "描述", "正文"));
    }

    @Test
    void invalidSkillFileIsSkipped() throws Exception {
        Path broken = globalDir.resolve("broken-skill");
        Files.createDirectories(broken);
        Files.writeString(broken.resolve("SKILL.md"), "没有 frontmatter 的内容", StandardCharsets.UTF_8);
        service.save("admin", true, "global", "good-skill", "正常技能", "正文");

        List<AgentXSkillItem> items = service.list("alice", "all");
        assertEquals(1, items.size());
        assertEquals("good-skill", items.get(0).name());
    }
}
