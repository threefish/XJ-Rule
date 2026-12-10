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
import cn.xjbpm.rule.repository.SkillRepository;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 技能管理 → AgentX 目录镜像：幂等、原生优先、失效清理与写保护。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSkillBridgeTest {

    @TempDir
    Path root;

    private final AtomicLong ids = new AtomicLong(1);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private SkillRepository repository;
    private AgentXBeans beans;
    private AgentXSkillBridge bridge;
    private AgentXSkillService skillService;
    private Path globalDir;
    private Path aliceWorkspace;

    @BeforeEach
    void setUp() {
        globalDir = root.resolve("global-skills");
        aliceWorkspace = root.resolve("alice");
        repository = mock(SkillRepository.class);
        beans = mock(AgentXBeans.class);
        when(beans.globalSkillsDir()).thenReturn(globalDir);
        when(beans.userWorkspace("alice")).thenReturn(aliceWorkspace);
        bridge = new AgentXSkillBridge(repository, beans, new AgentXProperties(), objectMapper);
        skillService = new AgentXSkillService(beans, new AgentXProperties(), objectMapper);
    }

    @Test
    void mirrorsBuiltinAndPersonalSkills() throws Exception {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理", "记住用户偏好", "记忆正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of(skill("my-report", "报表助手", "生成报表", "报表正文", false, "alice")));

        bridge.syncUser("alice");

        assertTrue(Files.isRegularFile(globalDir.resolve("agent-memory").resolve("SKILL.md")));
        assertTrue(Files.isRegularFile(aliceWorkspace.resolve("skills").resolve("my-report").resolve("SKILL.md")));

        List<AgentXSkillItem> items = skillService.list("alice", "all");
        AgentXSkillItem builtin = items.stream().filter(i -> i.name().equals("agent-memory")).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, builtin.builtin());
        assertEquals("记忆管理", builtin.displayName());
        assertTrue(builtin.mirrored());
        assertFalse(builtin.files().contains(AgentXSkillMirror.MARKER_FILE), "镜像标记不暴露为资料文件");

        assertTrue(skillService.read("alice", "all", "my-report", null).content().contains("报表正文"));
    }

    @Test
    void syncIsIdempotent() throws Exception {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理", "记住用户偏好", "记忆正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        bridge.syncUser("alice");
        Path skillFile = globalDir.resolve("agent-memory").resolve("SKILL.md");
        FileTime first = Files.getLastModifiedTime(skillFile);

        bridge.syncUser("alice");
        assertEquals(first, Files.getLastModifiedTime(skillFile), "内容未变时不应重写文件");
    }

    @Test
    void updatesChangedContent() throws Exception {
        SkillEntity entity = skill("agent-memory", "记忆管理", "旧说明", "旧正文", true, null);
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());
        bridge.syncUser("alice");

        entity.setDescription("新说明");
        entity.setContent("新正文");
        bridge.syncUser("alice");

        String markdown = Files.readString(globalDir.resolve("agent-memory").resolve("SKILL.md"),
                StandardCharsets.UTF_8);
        assertTrue(markdown.contains("新说明"));
        assertTrue(markdown.contains("新正文"));
        assertTrue(skillService.read("alice", "global", "agent-memory", null).content().contains("新正文"));
    }

    @Test
    void nativeDirectoryIsNeverOverwrittenOrCleaned() throws Exception {
        Path nativeDir = globalDir.resolve("native-skill");
        Files.createDirectories(nativeDir);
        Files.writeString(nativeDir.resolve("SKILL.md"),
                "---\nname: native-skill\ndescription: 原生\n---\n\n原生正文", StandardCharsets.UTF_8);

        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("native-skill", "冲突技能", "DB 说明", "DB 正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        bridge.syncUser("alice");

        String markdown = Files.readString(nativeDir.resolve("SKILL.md"), StandardCharsets.UTF_8);
        assertTrue(markdown.contains("原生正文"), "原生技能内容不能被镜像覆盖");
        assertFalse(Files.exists(nativeDir.resolve(AgentXSkillMirror.MARKER_FILE)));
    }

    @Test
    void staleMirrorIsRemovedButNativeRemains() throws Exception {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理", "说明", "正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());
        bridge.syncUser("alice");
        Path mirrored = globalDir.resolve("agent-memory");
        assertTrue(Files.isDirectory(mirrored));

        Path nativeDir = globalDir.resolve("native-skill");
        Files.createDirectories(nativeDir);
        Files.writeString(nativeDir.resolve("SKILL.md"),
                "---\nname: native-skill\ndescription: 原生\n---\n\n原生正文", StandardCharsets.UTF_8);

        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of());
        bridge.syncUser("alice");

        assertFalse(Files.exists(mirrored), "失效镜像目录应被清理");
        assertTrue(Files.isDirectory(nativeDir), "原生目录不受清理影响");
    }

    @Test
    void illegalSkillKeyIsSkipped() throws Exception {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("../escape", "越界", "说明", "正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        bridge.syncUser("alice");

        assertFalse(Files.exists(root.resolve("escape")));
        assertTrue(Files.isDirectory(globalDir));
    }

    @Test
    void multiLineDescriptionIsFlattened() {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理",
                        "第一行\n第二行\r\n第三行", "正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        bridge.syncUser("alice");

        AgentXSkillItem item = skillService.list("alice", "global").get(0);
        assertEquals("第一行 第二行 第三行", item.description());
        assertNotNull(item.updateTime());
    }

    @Test
    void cleanupLeavesOtherOwnerMirrorUntouched() throws Exception {
        Path foreignDir = aliceWorkspace.resolve("skills").resolve("bob-skill");
        Files.createDirectories(foreignDir);
        Files.writeString(foreignDir.resolve("SKILL.md"),
                "---\nname: bob-skill\ndescription: bob\n---\n\nbob 正文", StandardCharsets.UTF_8);
        new AgentXSkillMirror(99, "bob-skill", false, "bob", "Bob 技能", "hash")
                .write(foreignDir, objectMapper);

        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of());
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        bridge.syncUser("alice");

        assertTrue(Files.isDirectory(foreignDir), "不能清理其他用户的镜像目录");
    }

    @Test
    void mirroredSkillIsReadOnlyThroughAgentXApi() {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理", "说明", "正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());
        bridge.syncUser("alice");

        AgentXException saveError = assertThrows(AgentXException.class,
                () -> skillService.save("alice", true, "global", "agent-memory", "改说明", "改正文"));
        assertEquals(AgentXException.CODE_INVALID_STATE, saveError.getCode());

        AgentXException deleteError = assertThrows(AgentXException.class,
                () -> skillService.delete("alice", true, "global", "agent-memory"));
        assertEquals(AgentXException.CODE_INVALID_STATE, deleteError.getCode());
        assertTrue(Files.isDirectory(globalDir.resolve("agent-memory")));
    }

    @Test
    void concurrentSyncKeepsSingleCopy() throws Exception {
        when(repository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(skill("agent-memory", "记忆管理", "说明", "正文", true, null)));
        when(repository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc("alice"))
                .thenReturn(List.of());

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            for (int i = 0; i < 4; i++) {
                pool.submit(() -> {
                    start.await();
                    bridge.syncUser("alice");
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        try (var children = Files.list(globalDir)) {
            assertEquals(List.of("agent-memory"),
                    children.filter(Files::isDirectory).map(p -> p.getFileName().toString()).toList());
        }
    }

    private SkillEntity skill(String key, String name, String description, String content,
                              boolean builtin, String ownerId) {
        SkillEntity entity = new SkillEntity();
        entity.setId(ids.getAndIncrement());
        entity.setSkillKey(key);
        entity.setName(name);
        entity.setDescription(description);
        entity.setContent(content);
        entity.setBuiltin(builtin);
        entity.setOwnerId(ownerId);
        entity.setEnabled(true);
        return entity;
    }
}
