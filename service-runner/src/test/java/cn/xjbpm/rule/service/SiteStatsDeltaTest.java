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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点统计的增量维护：写入路径不再全盘扫描，统计值必须按增量正确累加
 */
class SiteStatsDeltaTest {

    private SiteRepository siteRepository;
    private SiteService siteService;
    private SiteEntity site;

    @BeforeEach
    void setUp() {
        siteRepository = mock(SiteRepository.class);
        siteService = new SiteService(siteRepository, mock(SysUserRepository.class),
                new SiteProperties(), mock(FileAccessUrlHelper.class), mock(SiteDbService.class),
                mock(CryptoService.class));
        site = new SiteEntity();
        site.setSiteKey("site-a");
        site.setOwnerId("alice");
        site.setFileCount(3);
        site.setTotalSize(1000L);
        when(siteRepository.findBySiteKey("site-a")).thenReturn(Optional.of(site));
    }

    @Test
    void currentStatsReadsPersistedValues() {
        SiteService.SiteStats stats = siteService.currentStats("site-a");
        assertThat(stats.fileCount()).isEqualTo(3);
        assertThat(stats.totalSize()).isEqualTo(1000L);
    }

    @Test
    void currentStatsFallsBackToZeroWhenSiteMissing() {
        SiteService.SiteStats stats = siteService.currentStats("missing");
        assertThat(stats.fileCount()).isZero();
        assertThat(stats.totalSize()).isZero();
    }

    @Test
    void createAddsOneFileAndIncomingBytes() {
        siteService.applyFileDelta("site-a", 1, 500L);

        assertThat(site.getFileCount()).isEqualTo(4);
        assertThat(site.getTotalSize()).isEqualTo(1500L);
        assertThat(site.getLastWriteTime()).isNotNull();
        verify(siteRepository).save(site);
    }

    @Test
    void overwriteOnlyChangesSize() {
        siteService.applyFileDelta("site-a", 0, -200L);

        assertThat(site.getFileCount()).isEqualTo(3);
        assertThat(site.getTotalSize()).isEqualTo(800L);
    }

    @Test
    void deleteClampsAtZero() {
        siteService.applyFileDelta("site-a", -10, -5000L);

        assertThat(site.getFileCount()).isZero();
        assertThat(site.getTotalSize()).isZero();
    }

    @Test
    void noOpDeltaDoesNotHitDatabase() {
        siteService.applyFileDelta("site-a", 0, 0L);

        verify(siteRepository, never()).save(any());
    }
}
