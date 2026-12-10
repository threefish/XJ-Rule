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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 站点数据库连接池：空闲淘汰与池数上限
 */
class SiteDbServicePoolTest {

    @TempDir
    Path root;

    private SiteDbService service(int maxPools) {
        SiteProperties properties = new SiteProperties();
        properties.setPath(root.toString());
        properties.setDbMaxPools(maxPools);
        // 关闭按时间淘汰，测试只验证 LRU 与关闭语义
        properties.setDbIdleMinutes(0);
        return new SiteDbService(properties);
    }

    @Test
    void lruEvictsLeastRecentlyUsedIdlePool() throws Exception {
        SiteDbService service = service(1);
        try (Connection ignored = service.connection("site-a")) {
            assertThat(service.activePoolCount()).isEqualTo(1);
        }
        try (Connection ignored = service.connection("site-b")) {
            assertThat(service.activePoolCount()).isEqualTo(1);
        }
        // site-a 的池已被淘汰，重新访问要能透明地再建一个
        try (Connection connection = service.connection("site-a"); Statement statement = connection.createStatement();
             ResultSet set = statement.executeQuery("select count(*) from site_record")) {
            assertThat(set.next()).isTrue();
            assertThat(service.activePoolCount()).isEqualTo(1);
        }
        service.closeAll();
    }

    @Test
    void reusingSameSiteDoesNotGrowPoolCount() throws Exception {
        SiteDbService service = service(4);
        for (int i = 0; i < 5; i++) {
            try (Connection ignored = service.connection("site-a")) {
                assertThat(service.activePoolCount()).isEqualTo(1);
            }
        }
        service.closeAll();
        assertThat(service.activePoolCount()).isZero();
    }

    @Test
    void closeReleasesPoolAndReopenSeesExistingData() throws Exception {
        SiteDbService service = service(4);
        try (Connection connection = service.connection("site-a"); Statement statement = connection.createStatement()) {
            statement.execute("insert into site_record(form_key, data, created_at) values ('f', '{}', '2026-01-01')");
        }
        assertThat(service.dbExists("site-a")).isTrue();
        service.close("site-a");
        assertThat(service.activePoolCount()).isZero();

        try (Connection connection = service.connection("site-a"); Statement statement = connection.createStatement();
             ResultSet set = statement.executeQuery("select count(*) from site_record")) {
            assertThat(set.next()).isTrue();
            assertThat(set.getInt(1)).isEqualTo(1);
        }
        service.closeAll();
    }

    @Test
    void idleSweepKeepsPoolWithinTtl() throws Exception {
        SiteProperties properties = new SiteProperties();
        properties.setPath(root.toString());
        properties.setDbMaxPools(4);
        properties.setDbIdleMinutes(60);
        SiteDbService service = new SiteDbService(properties);
        try (Connection ignored = service.connection("site-a")) {
            assertThat(service.activePoolCount()).isEqualTo(1);
        }
        service.sweepIdlePools();
        assertThat(service.activePoolCount()).isEqualTo(1);
        service.closeAll();
    }
}
