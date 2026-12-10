/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.repository.ChatAttachmentRepository;
import cn.xjbpm.rule.repository.entity.ChatAttachmentEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 插件产出目录（__artifactDir）登记为会话附件
 */
class ChatFileAttachmentServiceArtifactTest {

    @TempDir
    Path tempDir;

    private ChatAttachmentRepository repository;
    private ChatFileAttachmentService service;
    private Path artifactDir;

    @BeforeEach
    void setUp() throws Exception {
        RuleProperties properties = mock(RuleProperties.class);
        when(properties.getAttachmentPath()).thenReturn(tempDir.resolve("attachments").toString());

        repository = mock(ChatAttachmentRepository.class);
        when(repository.existsBySessionIdAndOriginalName(anyString(), anyString())).thenReturn(false);
        AtomicLong ids = new AtomicLong();
        when(repository.save(any(ChatAttachmentEntity.class))).thenAnswer(invocation -> {
            ChatAttachmentEntity entity = invocation.getArgument(0);
            entity.setId(ids.incrementAndGet());
            return entity;
        });

        AttachmentAccessCodeService accessCodeService = mock(AttachmentAccessCodeService.class);
        AtomicLong codes = new AtomicLong();
        when(accessCodeService.assign(any(ChatAttachmentEntity.class))).thenAnswer(invocation -> {
            ChatAttachmentEntity entity = invocation.getArgument(0);
            entity.setAccessCode("CODE" + codes.incrementAndGet());
            return entity.getAccessCode();
        });

        FileAccessUrlHelper urlHelper = mock(FileAccessUrlHelper.class);
        when(urlHelper.buildAccessUrl(anyString())).thenAnswer(invocation -> "https://files/" + invocation.getArgument(0));

        AttachmentAccessService accessService = mock(AttachmentAccessService.class);
        when(accessService.ownerForSession(anyString())).thenReturn("alice");

        service = new ChatFileAttachmentService(properties, repository, accessCodeService, urlHelper, accessService);
        artifactDir = tempDir.resolve("artifacts");
        Files.createDirectories(artifactDir);
    }

    @Test
    void registersRegularFilesAndInjectsFileIds() throws Exception {
        Files.writeString(artifactDir.resolve("a.txt"), "hello", StandardCharsets.UTF_8);
        Files.writeString(artifactDir.resolve("b.json"), "{\"ok\":true}", StandardCharsets.UTF_8);
        Map<String, Object> result = new LinkedHashMap<>();

        service.attachGeneratedArtifacts(result, artifactDir, "s1");

        assertThat(result.get("fileIds")).isEqualTo(List.of(1L, 2L));
        List<?> attachments = (List<?>) result.get("fileAttachments");
        assertThat(attachments).hasSize(2);
        Map<?, ?> first = (Map<?, ?>) attachments.get(0);
        assertThat(first.get("fileName")).isEqualTo("a.txt");
        assertThat(first.get("mimeType")).isEqualTo("text/plain");
        assertThat(first.get("fileSize")).isEqualTo(5L);
        assertThat(first.get("downloadUrl")).isEqualTo("https://files/CODE1");

        Path saved = tempDir.resolve("attachments").resolve("chat")
                .resolve(java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE));
        try (var stream = Files.list(saved)) {
            assertThat(stream.map(path -> path.getFileName().toString()).toList())
                    .anyMatch(name -> name.endsWith("_a.txt"))
                    .anyMatch(name -> name.endsWith("_b.json"));
        }
    }

    @Test
    void singleFileAlsoSetsFileIdTopLevel() throws Exception {
        Files.writeString(artifactDir.resolve("report.csv"), "a,b\n", StandardCharsets.UTF_8);
        Map<String, Object> result = new LinkedHashMap<>();

        service.attachGeneratedArtifacts(result, artifactDir, "s1");

        assertThat(result.get("fileId")).isEqualTo(1L);
        assertThat(result.get("fileIds")).isEqualTo(List.of(1L));
    }

    @Test
    void skipsSubdirectoriesEmptyFilesAndExistingAttachments() throws Exception {
        Files.writeString(artifactDir.resolve("empty.txt"), "");
        Files.createDirectories(artifactDir.resolve("nested"));
        Files.writeString(artifactDir.resolve("nested").resolve("hidden.txt"), "x");
        Map<String, Object> result = new LinkedHashMap<>();

        service.attachGeneratedArtifacts(result, artifactDir, "s1");
        assertThat(result).doesNotContainKeys("fileId", "fileIds");
        verify(repository, never()).save(any(ChatAttachmentEntity.class));

        Files.writeString(artifactDir.resolve("real.txt"), "x");
        result.put("fileId", 99L);
        service.attachGeneratedArtifacts(result, artifactDir, "s1");
        assertThat(result.get("fileId")).isEqualTo(99L);
        assertThat(result).doesNotContainKey("fileIds");
        verify(repository, never()).save(any(ChatAttachmentEntity.class));
    }

    @Test
    void capsRegisteredFilesAtTwenty() throws Exception {
        for (int i = 0; i < 21; i++) {
            Files.writeString(artifactDir.resolve(String.format("f%02d.txt", i)), "x", StandardCharsets.UTF_8);
        }
        Map<String, Object> result = new LinkedHashMap<>();

        service.attachGeneratedArtifacts(result, artifactDir, "s1");

        assertThat((List<?>) result.get("fileIds")).hasSize(20);
    }

    @Test
    void missingSessionSkipsRegistration() throws Exception {
        Files.writeString(artifactDir.resolve("a.txt"), "hello", StandardCharsets.UTF_8);
        Map<String, Object> result = new LinkedHashMap<>();

        service.attachGeneratedArtifacts(result, artifactDir, " ");

        assertThat(result).isEmpty();
        verify(repository, never()).save(any(ChatAttachmentEntity.class));
    }
}
