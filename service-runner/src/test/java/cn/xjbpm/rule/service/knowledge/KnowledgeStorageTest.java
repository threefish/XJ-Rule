/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.properties.RuleProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 知识库文档磁盘侧：命名、源文件定位与清理
 */
class KnowledgeStorageTest {

    @TempDir
    Path tempDir;

    private KnowledgeStorage storage;

    @BeforeEach
    void setUp() {
        RuleProperties properties = new RuleProperties();
        properties.setAttachmentPath(tempDir.toString());
        storage = new KnowledgeStorage(properties);
    }

    @Test
    void storedNameUsesDocIdPrefixAndSanitizes() {
        assertThat(storage.storedName(7L, "a/b c.pdf")).isEqualTo("7_a_b_c.pdf");
        assertThat(storage.storedName(7L, "  ")).isEqualTo("7_document");
    }

    @Test
    void findSourcePrefersDocIdPrefix() throws Exception {
        Path dir = storage.dir(1L);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("21_legacy.txt"), "old");
        Files.writeString(dir.resolve("2_new.txt"), "new");

        assertThat(storage.findSource(1L, 2L, "new.txt", LocalDateTime.now())).contains(dir.resolve("2_new.txt"));
    }

    @Test
    void legacyNameIsMatchedOnlyWhenUniqueAndTimeAligned() throws Exception {
        Path dir = storage.dir(1L);
        Files.createDirectories(dir);
        LocalDateTime created = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
        long stamp = created.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        Path first = dir.resolve(stamp + "_report.pdf");
        Path second = dir.resolve((stamp + 1000) + "_report.pdf");
        Files.writeString(first, "a");
        Files.writeString(second, "b");

        // 两份同名老文件，无法判断哪份属于该文档：宁可留着也不删错
        assertThat(storage.findSource(1L, 99L, "report.pdf", created)).isEmpty();

        Files.delete(second);
        assertThat(storage.findSource(1L, 99L, "report.pdf", created)).contains(first);

        // 同名但时间对不上（别的文档上传的），不能认领
        assertThat(storage.findSource(1L, 99L, "report.pdf", created.plusDays(3))).isEmpty();
    }

    @Test
    void deleteSourceRemovesOnlyThatDocumentFile() throws Exception {
        Path dir = storage.dir(1L);
        Files.createDirectories(dir);
        Path target = dir.resolve("5_a.txt");
        Path other = dir.resolve("6_b.txt");
        Files.writeString(target, "a");
        Files.writeString(other, "b");

        storage.deleteSource(1L, 5L, "a.txt", LocalDateTime.now());

        assertThat(Files.exists(target)).isFalse();
        assertThat(Files.exists(other)).isTrue();
    }

    @Test
    void deleteKnowledgeDirRemovesWholeTree() throws Exception {
        Path dir = storage.dir(1L);
        Files.createDirectories(dir.resolve("nested"));
        Files.writeString(dir.resolve("nested/a.txt"), "a");

        storage.deleteKnowledgeDir(1L);

        assertThat(Files.exists(dir)).isFalse();
    }
}
