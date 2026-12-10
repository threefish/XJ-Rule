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
package cn.xjbpm.rule.agentx.artifact;

import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.agentx.config.AgentXBeans;
import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.session.AgentXSessionService;
import cn.xjbpm.rule.agentx.stream.AgentXEventPublisher;
import cn.xjbpm.rule.agentx.stream.AgentXEventType;
import cn.xjbpm.rule.repository.AgentXArtifactRepository;
import cn.xjbpm.rule.repository.entity.AgentXArtifactEntity;
import cn.xjbpm.rule.repository.entity.AgentXSessionEntity;
import cn.xjbpm.rule.service.filewriter.FileWriterStrategy;
import cn.xjbpm.rule.service.filewriter.TextFileWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 产出：落盘、事件、归属校验、大小上限与路径穿越拦截。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXArtifactServiceTest {

    @TempDir
    Path root;

    private AgentXArtifactRepository repository;
    private AgentXSessionService sessionService;
    private AgentXEventPublisher eventPublisher;
    private AgentXProperties properties;
    private AgentXArtifactService service;

    @BeforeEach
    void setUp() {
        repository = mock(AgentXArtifactRepository.class);
        sessionService = mock(AgentXSessionService.class);
        eventPublisher = mock(AgentXEventPublisher.class);
        properties = new AgentXProperties();

        AgentXBeans beans = mock(AgentXBeans.class);
        when(beans.artifactRoot()).thenReturn(root);
        when(beans.userArtifacts("alice")).thenReturn(root.resolve("alice"));
        when(sessionService.getOwned(anyString(), anyString(), anyBoolean()))
                .thenReturn(new AgentXSessionEntity());
        when(repository.save(any(AgentXArtifactEntity.class))).thenAnswer(invocation -> {
            AgentXArtifactEntity entity = invocation.getArgument(0);
            entity.setId(7L);
            return entity;
        });

        List<FileWriterStrategy> writers = List.of(new TextFileWriter());
        service = new AgentXArtifactService(repository, sessionService, beans, properties, eventPublisher, writers);
    }

    @Test
    void writesGeneratedTextFileAndEmitsEvent() throws Exception {
        AgentXArtifactEntity entity = service.writeGenerated("s1", "t1", "alice",
                "报表.txt", "txt", Map.of("text", "第一行\n第二行"));

        assertEquals(7L, entity.getId());
        assertEquals("报表.txt", entity.getName());
        assertEquals("text/plain", entity.getMime());
        assertEquals("s1", entity.getSessionId());
        assertTrue(entity.getSize() > 0, "大小必须来自实际字节数");
        Path file = root.resolve(entity.getStoragePath());
        assertTrue(Files.exists(file), "文件应落盘到产出根目录下");
        assertEquals("第一行\n第二行", Files.readString(file, StandardCharsets.UTF_8));

        verify(eventPublisher).emit(eq("s1"), eq("t1"), eq(AgentXEventType.ARTIFACT_CREATED), any());
    }

    @Test
    void sameTurnSameNameOverwritesTheSameArtifact() throws Exception {
        AgentXArtifactEntity first = service.writeGenerated("s1", "t1", "alice",
                "报表.txt", "txt", Map.of("text", "旧内容"));
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(first));

        AgentXArtifactEntity second = service.writeGenerated("s1", "t1", "alice",
                "报表.txt", "txt", Map.of("text", "新内容"));

        assertSame(first, second, "同轮次同名应复用同一行产出");
        assertEquals(first.getStoragePath(), second.getStoragePath(), "沿用原文件就地替换，不新增磁盘文件");
        try (var files = Files.list(root.resolve("alice").resolve("s1"))) {
            assertEquals(1, files.count(), "同轮次重复写同名文件只应有一份产物");
        }
        assertEquals("新内容", Files.readString(root.resolve(second.getStoragePath()), StandardCharsets.UTF_8));
        verify(eventPublisher, times(2)).emit(eq("s1"), eq("t1"), eq(AgentXEventType.ARTIFACT_CREATED), any());
    }

    @Test
    void differentTurnSameNameKeepsBothVersions() throws Exception {
        AgentXArtifactEntity first = service.writeGenerated("s1", "t1", "alice",
                "报表.txt", "txt", Map.of("text", "第一版"));
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(first));

        AgentXArtifactEntity second = service.writeGenerated("s1", "t2", "alice",
                "报表.txt", "txt", Map.of("text", "第二版"));

        assertNotEquals(first.getStoragePath(), second.getStoragePath(), "跨轮次同名仍是新版本");
        try (var files = Files.list(root.resolve("alice").resolve("s1"))) {
            assertEquals(2, files.count(), "历史版本全部保留");
        }
    }

    @Test
    void sameTurnSameNameDownloadKeepsSeparateArtifacts() throws Exception {
        AgentXArtifactEntity first = service.saveDownloaded("s1", "t1", "alice",
                "a.bin", "application/octet-stream", new byte[]{1, 2});
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(first));

        AgentXArtifactEntity second = service.saveDownloaded("s1", "t1", "alice",
                "a.bin", "application/octet-stream", new byte[]{3, 4});

        assertNotEquals(first.getStoragePath(), second.getStoragePath(), "下载的同名文件是不同产物，不覆写");
    }

    @Test
    void rejectsForeignSession() {
        when(sessionService.getOwned(eq("s1"), eq("bob"), anyBoolean()))
                .thenThrow(new AgentXException(AgentXException.CODE_NOT_FOUND, "会话不存在"));

        assertThrows(AgentXException.class, () -> service.writeGenerated("s1", "t1", "bob",
                "a.txt", "txt", Map.of("text", "x")));
    }

    @Test
    void rejectsUnsupportedFileType() {
        assertThrows(IllegalArgumentException.class, () -> service.writeGenerated("s1", "t1", "alice",
                "a.exe", "exe", Map.of("text", "x")));
    }

    @Test
    void rejectsOversizedDownload() {
        properties.setMaxArtifactBytes(4);

        assertThrows(IllegalArgumentException.class, () -> service.saveDownloaded("s1", "t1", "alice",
                "a.bin", "application/octet-stream", new byte[]{1, 2, 3, 4, 5}));
    }

    @Test
    void planWriteCreatesVersionedMarkdownFile() throws Exception {
        AgentXArtifactEntity entity = service.writePlanVersion("s1", "t1", "alice", "# 计划\n1. 第一步");

        assertEquals("计划-v1.md", entity.getName());
        assertEquals("text/markdown", entity.getMime());
        Path file = root.resolve(entity.getStoragePath());
        assertEquals("# 计划\n1. 第一步", Files.readString(file, StandardCharsets.UTF_8));
        verify(eventPublisher).emit(eq("s1"), eq("t1"), eq(AgentXEventType.ARTIFACT_CREATED), any());
    }

    @Test
    void planWriteReusesLatestVersionWhenContentUnchanged() {
        AgentXArtifactEntity first = service.writePlanVersion("s1", "t1", "alice", "# 计划");
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(first));

        AgentXArtifactEntity second = service.writePlanVersion("s1", "t1", "alice", "# 计划");

        assertSame(first, second, "内容未变化不应生成新版本");
        verify(repository, times(1)).save(any(AgentXArtifactEntity.class));
    }

    @Test
    void planWriteIncrementsVersionWhenContentChanges() {
        AgentXArtifactEntity first = service.writePlanVersion("s1", "t1", "alice", "# 计划");
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(first));

        AgentXArtifactEntity second = service.writePlanVersion("s1", "t1", "alice", "# 计划\n第二版内容");

        assertEquals("计划-v2.md", second.getName());
        verify(repository, times(2)).save(any(AgentXArtifactEntity.class));
    }

    @Test
    void latestPlanPicksNewestVersion() {
        AgentXArtifactEntity v1 = new AgentXArtifactEntity();
        v1.setId(1L);
        v1.setName("计划-v1.md");
        AgentXArtifactEntity v2 = new AgentXArtifactEntity();
        v2.setId(2L);
        v2.setName("计划-v2.md");
        when(repository.findBySessionIdOrderByIdDesc("s1")).thenReturn(List.of(v2, v1));

        assertEquals(java.util.Optional.of(v2), service.latestPlan("s1"));
    }

    @Test
    void rejectsStoragePathOutsideRoot() {
        AgentXArtifactEntity entity = new AgentXArtifactEntity();
        entity.setId(9L);
        entity.setSessionId("s1");
        entity.setStoragePath("../escape.txt");
        when(repository.findById(9L)).thenReturn(java.util.Optional.of(entity));

        AgentXException error = assertThrows(AgentXException.class,
                () -> service.read(entity));
        assertEquals(AgentXException.CODE_FORBIDDEN, error.getCode());
    }
}
