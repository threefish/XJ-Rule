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

import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.SiteRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 站点「目录 + 数据库行」的补偿：行没写成要清目录，行删失败要把目录搬回来
 */
class SiteServiceCompensationTest {

    @TempDir
    Path siteRoot;

    private SiteRepository siteRepository;
    private SiteDbService siteDbService;
    private SiteService siteService;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        siteDbService = mock(SiteDbService.class);
        SiteProperties properties = new SiteProperties();
        properties.setPath(siteRoot.toString());
        siteService = new SiteService(siteRepository, mock(SysUserRepository.class), properties,
                mock(FileAccessUrlHelper.class), siteDbService, mock(CryptoService.class));
        UserContext.setUsername("alice");
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void failedInsertRemovesCreatedDirectory() {
        SiteVO.Save request = new SiteVO.Save();
        request.setName("Demo");
        when(siteRepository.save(any(SiteEntity.class))).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> siteService.create(request, "MANUAL"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(Files.exists(siteRoot.resolve("demo"))).isFalse();
    }

    @Test
    void failedRowDeleteRestoresSiteDirectory() throws Exception {
        SiteEntity entity = new SiteEntity();
        entity.setId(1L);
        entity.setSiteKey("demo-site");
        entity.setOwnerId("alice");
        entity.setEntryPage("index.html");
        when(siteRepository.findById(1L)).thenReturn(Optional.of(entity));
        Path page = siteRoot.resolve("demo-site").resolve("index.html");
        Files.createDirectories(page.getParent());
        Files.writeString(page, "<html></html>");
        doThrow(new IllegalStateException("db down")).when(siteRepository).delete(entity);

        assertThatThrownBy(() -> siteService.delete(1L)).isInstanceOf(IllegalStateException.class);

        assertThat(Files.exists(page)).isTrue();
    }

    @Test
    void successfulDeleteMovesDirectoryToTrash() throws Exception {
        SiteEntity entity = new SiteEntity();
        entity.setId(1L);
        entity.setSiteKey("demo-site");
        entity.setOwnerId("alice");
        entity.setEntryPage("index.html");
        when(siteRepository.findById(1L)).thenReturn(Optional.of(entity));
        Path page = siteRoot.resolve("demo-site").resolve("index.html");
        Files.createDirectories(page.getParent());
        Files.writeString(page, "<html></html>");

        siteService.delete(1L);

        assertThat(Files.exists(siteRoot.resolve("demo-site"))).isFalse();
        Path trash = siteRoot.resolve(".trash").resolve("demo-site");
        assertThat(Files.isDirectory(trash)).isTrue();
    }
}
