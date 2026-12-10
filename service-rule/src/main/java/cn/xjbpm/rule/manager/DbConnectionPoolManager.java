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
import cn.xjbpm.rule.service.DbJdbcUrls;
import cn.xjbpm.rule.service.config.SysConfigChangedEvent;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * AI 直连数据源的连接池生命周期管理。
 * <p>
 * 关键约束：执行期间持读锁，关池必须拿写锁。Hikari 的 {@code close()} 会中断借出连接，
 * 所以任何回收/失效都只做“标记 + 稍后关闭”，绝不在有在途语句时断连。
 * <p>
 * 池键为 {@code {id}:{configHash}}：改 URL/账号/密码后自然走新池，旧池在途结束后由扫描器关闭。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class DbConnectionPoolManager {

    /**
     * 单条语句超时 watchdog 的执行间隔是 5 秒；配置表里的扫描间隔在方法内读取，改完立即生效
     */
    private static final long SCAN_TICK_MILLIS = 5_000L;

    private static final long DRAINING_WARN_MILLIS = 30 * 60_000L;

    private final RuleDatasourceProperties properties;

    private final Function<HikariConfig, HikariDataSource> poolFactory;

    private final LongSupplier clock;

    private final ScheduledExecutorService watchdog;

    private final Object guard = new Object();

    /**
     * 访问顺序即 LRU 顺序；所有读写都在 {@link #guard} 内完成
     */
    private final LinkedHashMap<String, PoolHolder> pools = new LinkedHashMap<>(16, 0.75f, true);

    /**
     * 已失效但还有在途执行的池；扫描器拿到写锁后再关闭
     */
    private final List<PoolHolder> draining = new ArrayList<>();

    private volatile long lastSweepMillis;

    @Autowired
    public DbConnectionPoolManager(RuleDatasourceProperties properties) {
        this(properties, HikariDataSource::new, System::currentTimeMillis, newWatchdog());
    }

    DbConnectionPoolManager(RuleDatasourceProperties properties,
                            Function<HikariConfig, HikariDataSource> poolFactory,
                            LongSupplier clock,
                            ScheduledExecutorService watchdog) {
        this.properties = properties;
        this.poolFactory = poolFactory;
        this.clock = clock;
        this.watchdog = watchdog;
        this.lastSweepMillis = clock.getAsLong();
    }

    /**
     * 借连接执行；返回前不释放读锁，调用方关闭连接后由本方法释放
     */
    public <T> T withConnection(DbConnectionEntity connection, ConnectionWork<T> work) {
        PoolHolder holder;
        try {
            holder = acquire(connection);
        } catch (RuntimeException e) {
            throw new IllegalStateException("数据源连接失败: " + safeMessage(e, connection.getPassword()));
        }
        try {
            try (Connection jdbcConnection = holder.pool.getConnection()) {
                return work.run(jdbcConnection);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("数据库执行失败: " + safeMessage(e, connection.getPassword()), e);
        } finally {
            holder.lastAccessMillis = clock.getAsLong();
            holder.lock.readLock().unlock();
        }
    }

    /**
     * 借连接并创建语句；语句看门狗保证超时一定能打断
     *
     * @param readOnly 读操作置只读，Hikari 归还连接时会自动重置
     */
    public <T> T withStatement(DbConnectionEntity connection, int timeoutSeconds, boolean readOnly,
                               StatementWork<T> work) {
        int timeout = Math.max(1, timeoutSeconds);
        return withConnection(connection, jdbcConnection -> {
            if (readOnly) {
                try {
                    jdbcConnection.setReadOnly(true);
                } catch (SQLException e) {
                    log.debug("设置只读连接失败（继续执行）: connection={}, cause={}", connection.getName(), safeMessage(e, null));
                }
            }
            try (Statement statement = jdbcConnection.createStatement()) {
                try {
                    statement.setQueryTimeout(timeout);
                } catch (SQLException e) {
                    log.debug("驱动不支持 setQueryTimeout，依赖看门狗取消: connection={}", connection.getName());
                }
                ScheduledFuture<?> cancelTask = scheduleCancel(statement, timeout, connection.getName());
                try {
                    return work.run(jdbcConnection, statement);
                } finally {
                    if (cancelTask != null) {
                        cancelTask.cancel(false);
                    }
                }
            }
        });
    }

    /**
     * 短生命周期探测连接，用于管理页“测试连接”
     */
    public TestOutcome test(String jdbcUrl, String username, String password,
                            DbType dbType, int timeoutSeconds) {
        long start = clock.getAsLong();
        HikariConfig config = baseConfig();
        config.setPoolName("db-test");
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(5_000L);
        config.setValidationTimeout(3_000L);
        config.setInitializationFailTimeout(5_000L);
        config.setDriverClassName(dbType.getDriverClass());
        config.setJdbcUrl(DbJdbcUrls.forConnection(jdbcUrl, dbType));
        if (hasText(username)) {
            config.setUsername(username.trim());
        }
        if (hasText(password)) {
            config.setPassword(password);
        }
        HikariDataSource pool = null;
        try {
            pool = poolFactory.apply(config);
            try (Connection jdbcConnection = pool.getConnection()) {
                int timeout = Math.max(1, Math.min(timeoutSeconds, 30));
                try (Statement statement = jdbcConnection.createStatement()) {
                    try {
                        statement.setQueryTimeout(timeout);
                    } catch (SQLException ignored) {
                        // 部分驱动不支持，探测语句足够简单
                    }
                    statement.execute("SELECT 1");
                }
                DatabaseMetaData metaData = jdbcConnection.getMetaData();
                return new TestOutcome(true, "连接成功",
                        metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
                        jdbcConnection.getCatalog(), clock.getAsLong() - start);
            }
        } catch (Exception e) {
            return new TestOutcome(false, safeMessage(e, password), null, null, null,
                    clock.getAsLong() - start);
        } finally {
            if (pool != null) {
                try {
                    pool.close();
                } catch (Exception e) {
                    log.debug("关闭测试连接池失败: cause={}", safeMessage(e, password));
                }
            }
        }
    }

    /**
     * 数据源配置变更/禁用/删除：移出活跃池，等在途执行结束后的扫描再关闭
     */
    public void invalidate(long connectionId, String reason) {
        String prefix = connectionId + ":";
        int moved = 0;
        synchronized (guard) {
            Iterator<Map.Entry<String, PoolHolder>> iterator = pools.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, PoolHolder> entry = iterator.next();
                if (!entry.getKey().startsWith(prefix)) {
                    continue;
                }
                PoolHolder holder = entry.getValue();
                holder.draining = true;
                holder.drainingSinceMillis = clock.getAsLong();
                iterator.remove();
                draining.add(holder);
                moved++;
            }
        }
        if (moved > 0) {
            log.info("数据源连接池标记失效: connectionId={}, reason={}, pools={}", connectionId, reason, moved);
        }
    }

    /**
     * 池参数变更：只排空当前空闲的池，在途池继续用旧参数直到自然空闲
     */
    public void evictIdleNow(String reason) {
        List<PoolHolder> toClose = new ArrayList<>();
        synchronized (guard) {
            Iterator<Map.Entry<String, PoolHolder>> iterator = pools.entrySet().iterator();
            while (iterator.hasNext()) {
                PoolHolder holder = iterator.next().getValue();
                if (!holder.lock.writeLock().tryLock()) {
                    continue;
                }
                try {
                    holder.closed = true;
                    iterator.remove();
                    toClose.add(holder);
                } finally {
                    holder.lock.writeLock().unlock();
                }
            }
        }
        closePools(toClose, reason);
    }

    @EventListener
    public void onConfigChanged(SysConfigChangedEvent event) {
        boolean poolChanged = event.keys().stream()
                .anyMatch(key -> key.startsWith("rule.datasource.pool-"));
        if (poolChanged) {
            evictIdleNow("config-changed");
            log.info("数据源池参数变更，已排空空闲池: poolMaxSize={}, poolMaxPools={}",
                    properties.getPoolMaxSize(), properties.getPoolMaxPools());
        }
    }

    /**
     * 固定 5 秒 tick：配置表里的扫描间隔与空闲时长都在这里读取，修改后无需重启
     */
    @Scheduled(fixedDelay = SCAN_TICK_MILLIS)
    public void sweepTick() {
        long now = clock.getAsLong();
        long scanMillis = Math.max(1, properties.getIdleScanSeconds()) * 1_000L;
        if (now - lastSweepMillis < scanMillis) {
            return;
        }
        lastSweepMillis = now;
        List<PoolHolder> toClose = new ArrayList<>();
        synchronized (guard) {
            sweepIdleLocked(now, toClose);
            sweepDrainingLocked(now, toClose);
        }
        closePools(toClose, "sweep");
    }

    @PreDestroy
    public void closeAll() {
        List<PoolHolder> all = new ArrayList<>();
        synchronized (guard) {
            all.addAll(pools.values());
            all.addAll(draining);
            pools.clear();
            draining.clear();
        }
        for (PoolHolder holder : all) {
            boolean locked = false;
            try {
                locked = holder.lock.writeLock().tryLock(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (!locked) {
                log.warn("关闭数据源连接池等待在途语句超时，将强制关闭: key={}", holder.key);
            }
            holder.closed = true;
            if (locked) {
                holder.lock.writeLock().unlock();
            }
            closeQuietly(holder.pool);
        }
        if (!all.isEmpty()) {
            log.info("数据源连接池全部关闭: pools={}", all.size());
        }
        watchdog.shutdownNow();
    }

    int activePoolCount() {
        synchronized (guard) {
            return pools.size();
        }
    }

    int drainingPoolCount() {
        synchronized (guard) {
            return draining.size();
        }
    }

    private PoolHolder acquire(DbConnectionEntity connection) {
        if (connection.getId() == null) {
            throw new IllegalArgumentException("数据源尚未保存");
        }
        String key = key(connection);
        for (int attempt = 0; attempt < 3; attempt++) {
            PoolHolder holder = acquireHolder(connection, key);
            holder.lock.readLock().lock();
            if (!holder.closed && !holder.draining) {
                holder.lastAccessMillis = clock.getAsLong();
                return holder;
            }
            holder.lock.readLock().unlock();
        }
        throw new IllegalStateException("数据源连接池正在重建，请稍后重试");
    }

    private PoolHolder acquireHolder(DbConnectionEntity connection, String key) {
        List<PoolHolder> toClose = new ArrayList<>();
        PoolHolder holder;
        boolean create;
        synchronized (guard) {
            holder = pools.get(key);
            create = holder == null || holder.closed || holder.draining;
            if (!create) {
                holder.lastAccessMillis = clock.getAsLong();
            }
        }
        if (!create) {
            return holder;
        }
        PoolHolder created = new PoolHolder(key, createPool(connection), clock);
        synchronized (guard) {
            PoolHolder current = pools.get(key);
            if (current != null && !current.closed && !current.draining) {
                // 并发建池：别人先放进去了，自己这份直接关掉
                current.lastAccessMillis = clock.getAsLong();
                toClose.add(created);
                holder = current;
            } else {
                holder = created;
                pools.put(key, holder);
                sweepIdleLocked(clock.getAsLong(), toClose);
                evictLruLocked(created, toClose);
            }
        }
        closePools(toClose, "duplicate-or-lru");
        return holder;
    }

    private void sweepIdleLocked(long now, List<PoolHolder> toClose) {
        long idleMillis = Math.max(1, properties.getPoolIdleMinutes()) * 60_000L;
        Iterator<Map.Entry<String, PoolHolder>> iterator = pools.entrySet().iterator();
        while (iterator.hasNext()) {
            PoolHolder holder = iterator.next().getValue();
            if (now - holder.lastAccessMillis < idleMillis) {
                continue;
            }
            // 拿不到写锁说明有在途 SQL，跳过后下次再试
            if (!holder.lock.writeLock().tryLock()) {
                continue;
            }
            try {
                holder.closed = true;
                iterator.remove();
                toClose.add(holder);
                log.info("数据源连接池空闲回收: key={}, idle={}s",
                        holder.key, (now - holder.lastAccessMillis) / 1_000L);
            } finally {
                holder.lock.writeLock().unlock();
            }
        }
    }

    private void sweepDrainingLocked(long now, List<PoolHolder> toClose) {
        Iterator<PoolHolder> iterator = draining.iterator();
        while (iterator.hasNext()) {
            PoolHolder holder = iterator.next();
            if (!holder.lock.writeLock().tryLock()) {
                if (!holder.drainingWarned && now - holder.drainingSinceMillis > DRAINING_WARN_MILLIS) {
                    holder.drainingWarned = true;
                    log.warn("数据源连接池失效后仍有长语句执行: key={}, draining={}min",
                            holder.key, (now - holder.drainingSinceMillis) / 60_000L);
                }
                continue;
            }
            try {
                holder.closed = true;
                iterator.remove();
                toClose.add(holder);
                log.info("数据源连接池失效回收: key={}", holder.key);
            } finally {
                holder.lock.writeLock().unlock();
            }
        }
    }

    private void evictLruLocked(PoolHolder newest, List<PoolHolder> toClose) {
        int max = Math.max(1, properties.getPoolMaxPools());
        if (pools.size() <= max) {
            return;
        }
        Iterator<Map.Entry<String, PoolHolder>> iterator = pools.entrySet().iterator();
        while (pools.size() > max && iterator.hasNext()) {
            PoolHolder holder = iterator.next().getValue();
            if (holder == newest || !holder.lock.writeLock().tryLock()) {
                continue;
            }
            try {
                holder.closed = true;
                iterator.remove();
                toClose.add(holder);
                log.info("数据源连接池超出上限按 LRU 回收: key={}", holder.key);
            } finally {
                holder.lock.writeLock().unlock();
            }
        }
    }

    private HikariDataSource createPool(DbConnectionEntity connection) {
        HikariConfig config = baseConfig();
        config.setPoolName("db-" + connection.getId());
        config.setDriverClassName(connection.getDbType().getDriverClass());
        config.setJdbcUrl(DbJdbcUrls.forConnection(connection.getJdbcUrl(), connection.getDbType()));
        if (hasText(connection.getUsername())) {
            config.setUsername(connection.getUsername().trim());
        }
        if (hasText(connection.getPassword())) {
            config.setPassword(connection.getPassword());
        }
        HikariDataSource pool = poolFactory.apply(config);
        log.info("数据源连接池创建: id={}, name={}, maxSize={}",
                connection.getId(), connection.getName(), config.getMaximumPoolSize());
        return pool;
    }

    private HikariConfig baseConfig() {
        HikariConfig config = new HikariConfig();
        config.setMaximumPoolSize(Math.max(1, properties.getPoolMaxSize()));
        config.setMinimumIdle(0);
        config.setIdleTimeout(Math.max(1, properties.getPoolIdleMinutes()) * 60_000L);
        config.setMaxLifetime(1_800_000L);
        config.setConnectionTimeout(10_000L);
        config.setValidationTimeout(5_000L);
        config.setInitializationFailTimeout(5_000L);
        config.setAutoCommit(true);
        return config;
    }

    private ScheduledFuture<?> scheduleCancel(Statement statement, int timeoutSeconds, String connectionName) {
        try {
            return watchdog.schedule(() -> {
                try {
                    statement.cancel();
                    log.warn("数据源语句超时，已请求取消: connection={}, timeout={}s", connectionName, timeoutSeconds);
                } catch (Exception e) {
                    log.warn("取消超时语句失败: connection={}, cause={}", connectionName, safeMessage(e, null));
                }
            }, timeoutSeconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException e) {
            log.debug("语句看门狗已关闭，跳过超时取消: connection={}", connectionName);
            return null;
        }
    }

    private void closePools(List<PoolHolder> holders, String reason) {
        for (PoolHolder holder : holders) {
            closeQuietly(holder.pool);
            log.info("数据源连接池关闭: key={}, reason={}", holder.key, reason);
        }
    }

    private void closeQuietly(HikariDataSource pool) {
        try {
            pool.close();
        } catch (Exception e) {
            log.warn("关闭数据源连接池异常: cause={}", safeMessage(e, null));
        }
    }

    private String key(DbConnectionEntity connection) {
        return connection.getId() + ":" + configHash(connection);
    }

    private static String configHash(DbConnectionEntity connection) {
        String raw = connection.getDbType().name()
                + "\n" + connection.getJdbcUrl()
                + "\n" + nullToEmpty(connection.getUsername())
                + "\n" + nullToEmpty(connection.getPassword());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                builder.append(String.format("%02x", digest[i]));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法计算数据源配置摘要", e);
        }
    }

    private static String safeMessage(Throwable throwable, String password) {
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getClass().getSimpleName();
        }
        if (password != null && !password.isBlank()) {
            message = message.replace(password, "******");
        }
        message = message.replaceAll("\\s+", " ").trim();
        return message.length() > 300 ? message.substring(0, 300) + "..." : message;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static ScheduledExecutorService newWatchdog() {
        return Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "db-stmt-watchdog");
            thread.setDaemon(true);
            return thread;
        });
    }

    @FunctionalInterface
    public interface ConnectionWork<T> {
        T run(Connection connection) throws SQLException;
    }

    @FunctionalInterface
    public interface StatementWork<T> {
        T run(Connection connection, Statement statement) throws SQLException;
    }

    public record TestOutcome(boolean success, String message, String productName,
                              String productVersion, String catalog, long elapsedMs) {
    }

    private static final class PoolHolder {

        private final String key;

        private final HikariDataSource pool;

        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

        private volatile long lastAccessMillis;

        private volatile boolean draining;

        private volatile long drainingSinceMillis;

        private volatile boolean drainingWarned;

        private volatile boolean closed;

        private PoolHolder(String key, HikariDataSource pool, LongSupplier clock) {
            this.key = key;
            this.pool = pool;
            this.lastAccessMillis = clock.getAsLong();
        }
    }
}
