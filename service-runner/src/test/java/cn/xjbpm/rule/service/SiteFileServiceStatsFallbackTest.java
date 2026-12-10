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
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.vo.SiteVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点统计增量写库失败时按磁盘重扫兜底：文件已经落盘，不能因为统计值写不进去就报写入失败
 */
class SiteFileServiceStatsFallbackTest {

    @TempDir
    Path siteRoot;

    private SiteService siteService;
    private SiteFileService fileService;

    @BeforeEach
    void setUp() {
        SiteProperties properties = new SiteProperties();
        properties.setPath(siteRoot.toString());
        siteService = mock(SiteService.class);
        fileService = new SiteFileService(properties, siteService, mock(SiteImageProcessor.class));
        when(siteService.currentStats("demo-site")).thenReturn(new SiteService.SiteStats(0, 0L));
        when(siteService.siteDir("demo-site")).thenReturn(siteRoot.resolve("demo-site"));
        when(siteService.newTrashBatch("demo-site"))
                .thenReturn(siteRoot.resolve(".trash/demo-site/20260101000000"));
        doThrow(new IllegalStateException("db down"))
                .when(siteService).applyFileDelta(anyString(), anyInt(), anyLong());
    }

    @Test
    void writeFallsBackToDiskRescanWhenDeltaFails() throws Exception {
        SiteEntity site = site();
        String content = "<html></html>";

        SiteVO.FileItem item = fileService.write(site, "index.html", content);

        assertThat(item.getSize()).isEqualTo(content.getBytes(StandardCharsets.UTF_8).length);
        assertThat(Files.exists(siteRoot.resolve("demo-site").resolve("index.html"))).isTrue();
        verify(siteService).refreshStats(site);
    }

    @Test
    void deleteFallsBackToDiskRescanWhenDeltaFails() throws Exception {
        SiteEntity site = site();
        Path file = siteRoot.resolve("demo-site").resolve("about.html");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "<html></html>");

        fileService.delete(site, "about.html");

        assertThat(Files.exists(file)).isFalse();
        verify(siteService).refreshStats(site);
    }

    private SiteEntity site() {
        SiteEntity site = new SiteEntity();
        site.setId(1L);
        site.setSiteKey("demo-site");
        site.setOwnerId("alice");
        site.setEntryPage("index.html");
        return site;
    }
}
