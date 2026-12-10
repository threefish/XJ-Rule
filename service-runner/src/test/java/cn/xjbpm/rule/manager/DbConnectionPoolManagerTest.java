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

package cn.xjbpm.rule.manager;

import cn.xjbpm.rule.properties.RuleDatasourceProperties;
import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import cn.xjbpm.rule.repository.enums.DbType;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DbConnectionPoolManagerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DbConnectionPoolManagerTest {

    private final AtomicLong now = new AtomicLong(1_700_000_000_000L);

    private final LongSupplier clock = now::get;

    private final List<HikariConfig> createdConfigs = new CopyOnWriteArrayList<>();

    private final List<HikariDataSource> createdPools = new CopyOnWriteArrayList<>();

    private final List<ExecutorService> executors = new ArrayList<>();

    private ScheduledExecutorService watchdog;

    private ScheduledFuture<?> watchdogFuture;

    private RuleDatasourceProperties properties;

    private DbConnectionPoolManager manager;

    private Connection pendingConnection;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new RuleDatasourceProperties();
        properties.setPoolIdleMinutes(5);
        properties.setIdleScanSeconds(30);
        properties.setPoolMaxSize(3);
        properties.setPoolMaxPools(20);
        watchdog = mock(ScheduledExecutorService.class);
        watchdogFuture = mock(ScheduledFuture.class);
        org.mockito.Mockito.doReturn(watchdogFuture)
                .when(watchdog).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        manager = new DbConnectionPoolManager(properties, this::fakePool, clock, watchdog);
    }

    @AfterEach
    void tearDown() {
        executors.forEach(ExecutorService::shutdownNow);
    }

    @Test
    void idlePoolIsReclaimedAfterConfiguredIdleMinutes() {
        DbConnectionEntity connection = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        manager.withConnection(connection, conn -> null);
        assertThat(manager.activePoolCount()).isEqualTo(1);

        now.addAndGet(TimeUnit.MINUTES.toMillis(5) + 1_000L);
        manager.sweepTick();

        assertThat(manager.activePoolCount()).isZero();
        verify(createdPools.get(0)).close();
    }

    @Test
    void inFlightExecutionIsNotReclaimedEvenAfterIdleWindow() throws Exception {
        DbConnectionEntity connection = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = newExecutor();
        Future<?> running = executor.submit(() -> manager.withConnection(connection, conn -> {
            started.countDown();
            await(release);
            return null;
        }));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        now.addAndGet(TimeUnit.MINUTES.toMillis(10));
        manager.sweepTick();

        assertThat(manager.activePoolCount()).isEqualTo(1);
        verify(createdPools.get(0), never()).close();

        release.countDown();
        running.get(5, TimeUnit.SECONDS);
        now.addAndGet(TimeUnit.MINUTES.toMillis(5) + 1_000L);
        manager.sweepTick();

        assertThat(manager.activePoolCount()).isZero();
        verify(createdPools.get(0)).close();
    }

    @Test
    void invalidateWaitsForInFlightExecutionBeforeClosing() throws Exception {
        DbConnectionEntity connection = connection(7L, "jdbc:mysql://127.0.0.1:3306/one");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = newExecutor();
        Future<?> running = executor.submit(() -> manager.withConnection(connection, conn -> {
            started.countDown();
            await(release);
            return null;
        }));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        manager.invalidate(7L, "test");
        now.addAndGet(TimeUnit.MINUTES.toMillis(1));
        manager.sweepTick();

        assertThat(manager.activePoolCount()).isZero();
        assertThat(manager.drainingPoolCount()).isEqualTo(1);
        verify(createdPools.get(0), never()).close();

        release.countDown();
        running.get(5, TimeUnit.SECONDS);
        now.addAndGet(TimeUnit.MINUTES.toMillis(1));
        manager.sweepTick();

        assertThat(manager.drainingPoolCount()).isZero();
        verify(createdPools.get(0)).close();
    }

    @Test
    void invalidateOnIdlePoolClosesItOnNextSweep() {
        DbConnectionEntity connection = connection(9L, "jdbc:mysql://127.0.0.1:3306/one");
        manager.withConnection(connection, conn -> null);

        manager.invalidate(9L, "disabled");
        assertThat(manager.activePoolCount()).isZero();
        assertThat(manager.drainingPoolCount()).isEqualTo(1);
        verify(createdPools.get(0), never()).close();

        now.addAndGet(TimeUnit.SECONDS.toMillis(31));
        manager.sweepTick();

        assertThat(manager.drainingPoolCount()).isZero();
        verify(createdPools.get(0)).close();
    }

    @Test
    void credentialChangeCreatesNewPoolAndLeavesOldOneDraining() {
        DbConnectionEntity connection = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        manager.withConnection(connection, conn -> null);

        connection.setJdbcUrl("jdbc:mysql://127.0.0.1:3306/two");
        manager.withConnection(connection, conn -> null);

        assertThat(createdConfigs).hasSize(2);
        assertThat(createdConfigs.get(0).getJdbcUrl()).isNotEqualTo(createdConfigs.get(1).getJdbcUrl());
        assertThat(manager.activePoolCount()).isEqualTo(2);

        manager.invalidate(1L, "config-changed");
        assertThat(manager.activePoolCount()).isZero();
        assertThat(manager.drainingPoolCount()).isEqualTo(2);
    }

    @Test
    void exceedingPoolLimitEvictsLeastRecentlyUsedIdlePool() {
        properties.setPoolMaxPools(1);
        DbConnectionEntity first = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        DbConnectionEntity second = connection(2L, "jdbc:mysql://127.0.0.1:3306/two");

        manager.withConnection(first, conn -> null);
        manager.withConnection(second, conn -> null);

        assertThat(manager.activePoolCount()).isEqualTo(1);
        verify(createdPools.get(0)).close();
        verify(createdPools.get(1), never()).close();
    }

    @Test
    void poolConfigChangesEvictOnlyIdlePools() {
        DbConnectionEntity connection = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        manager.withConnection(connection, conn -> null);

        manager.evictIdleNow("pool-config");

        assertThat(manager.activePoolCount()).isZero();
        verify(createdPools.get(0)).close();

        manager.withConnection(connection, conn -> null);
        assertThat(manager.activePoolCount()).isEqualTo(1);
        assertThat(createdConfigs.get(1).getMaximumPoolSize()).isEqualTo(3);
    }

    @Test
    void statementExecutionAppliesReadOnlyTimeoutAndWatchdog() throws Exception {
        DbConnectionEntity connection = connection(1L, "jdbc:mysql://127.0.0.1:3306/one");
        Connection jdbcConnection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(jdbcConnection.createStatement()).thenReturn(statement);
        pendingConnection = jdbcConnection;

        Integer result = manager.withStatement(connection, 30, true, (conn, stmt) -> 7);

        assertThat(result).isEqualTo(7);
        verify(jdbcConnection).setReadOnly(true);
        verify(statement).setQueryTimeout(30);
        verify(watchdog).schedule(any(Runnable.class), eq(30L), eq(TimeUnit.SECONDS));
        verify(watchdogFuture).cancel(false);
    }

    @Test
    void testConnectionReturnsMetadataOnSuccess() throws Exception {
        Connection jdbcConnection = mock(Connection.class);
        java.sql.DatabaseMetaData metaData = mock(java.sql.DatabaseMetaData.class);
        Statement statement = mock(Statement.class);
        when(jdbcConnection.createStatement()).thenReturn(statement);
        when(jdbcConnection.getMetaData()).thenReturn(metaData);
        when(jdbcConnection.getCatalog()).thenReturn("rule");
        when(metaData.getDatabaseProductName()).thenReturn("MySQL");
        when(metaData.getDatabaseProductVersion()).thenReturn("8.0.36");
        pendingConnection = jdbcConnection;

        DbConnectionPoolManager.TestOutcome outcome = manager.test(
                "jdbc:mysql://127.0.0.1:3306/rule", "root", "secret", DbType.MYSQL, 10);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.productName()).isEqualTo("MySQL");
        assertThat(outcome.productVersion()).isEqualTo("8.0.36");
        assertThat(outcome.catalog()).isEqualTo("rule");
        verify(statement).execute("SELECT 1");
        verify(createdPools.get(0)).close();
    }

    private HikariDataSource fakePool(HikariConfig config) {
        createdConfigs.add(config);
        HikariDataSource pool = mock(HikariDataSource.class);
        Connection connection = pendingConnection != null ? pendingConnection : mock(Connection.class);
        pendingConnection = null;
        try {
            when(pool.getConnection()).thenReturn(connection);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        createdPools.add(pool);
        return pool;
    }

    private ExecutorService newExecutor() {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        executors.add(executor);
        return executor;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static DbConnectionEntity connection(Long id, String jdbcUrl) {
        DbConnectionEntity entity = new DbConnectionEntity();
        entity.setId(id);
        entity.setName("ds-" + id);
        entity.setDbType(DbType.MYSQL);
        entity.setJdbcUrl(jdbcUrl);
        entity.setUsername("user");
        entity.setPassword("secret");
        return entity;
    }
}
