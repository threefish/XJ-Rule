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
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 站点数据库（一站一个 sqlite 文件）的连接与文件生命周期
 * <p>
 * 库文件固定放在 {@code {siteRoot}/.db/{siteKey}.sqlite}，与 .trash/.tmp 同级：站点标识不允许带点号，
 * 站点内路径也不允许点开头的段，所以这个文件天然进不了托管链路和文件清单，
 * 反过来也意味着任何"把数据库放进站点目录"的想法都会同时破坏这两条边界。
 * <p>
 * 每个站点一个连接池，池大小固定为 1：连接本身就是互斥量，写串行化不需要再套一层应用锁。
 * 低频小表单场景下这是最省事的正确做法，也天然规避了 sqlite 的多连接写锁冲突。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteDbService {

    /** 站点标识会拼进文件路径，这里必须是和管理端建站时同一套规则 */
    private static final Pattern SITE_KEY_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");

    private static final int SCHEMA_VERSION = 2;

    /**
     * v2 加的来源列。按 table_info 补齐而不是照版本号推算：库里已有这列时 ALTER 会报错，
     * 而对 v1 的老库 ALTER 是唯一不动数据的做法
     */
    private static final List<String> CONTEXT_COLUMNS =
            List.of("ip", "ua", "device", "browser", "os", "referer");

    private final SiteProperties siteProperties;

    /**
     * 按访问顺序排序的池表：迭代顺序即 LRU 顺序，超出上限时从最久未用的一端淘汰。
     * 所有对 map 的读写都在 {@link #poolGuard} 内完成，关池放到锁外（Hikari.close 会等连接归还）
     */
    private final Object poolGuard = new Object();

    private final LinkedHashMap<String, PoolHolder> pools = new LinkedHashMap<>(16, 0.75f, true);

    private static final class PoolHolder {
        private final HikariDataSource pool;
        private volatile long lastAccessMillis = System.currentTimeMillis();
        private volatile boolean closed;

        private PoolHolder(HikariDataSource pool) {
            this.pool = pool;
        }

        /**
         * 有借出连接时不能关池，否则正在用的 Connection 会被强制断开
         */
        private boolean idle() {
            return pool.getHikariPoolMXBean() == null
                    || pool.getHikariPoolMXBean().getActiveConnections() == 0;
        }
    }

    /**
     * 借一条连接，调用方负责 close()。同一次业务里要连着做几条语句就复用同一条连接，
     * 池大小为 1 时这才叫串行，否则语句之间会被别的线程插入
     */
    public Connection connection(String siteKey) {
        String key = safeKey(siteKey);
        for (int attempt = 0; ; attempt++) {
            PoolHolder holder = acquire(key);
            try {
                return holder.pool.getConnection();
            } catch (SQLException e) {
                // 极端情况下池刚被空闲/LRU 回收，重取一次新池；第二次仍失败才是真失败
                if (holder.closed && attempt == 0) {
                    continue;
                }
                throw new IllegalStateException("站点数据库连接失败: " + key + "（" + message(e) + "）", e);
            }
        }
    }

    public boolean dbExists(String siteKey) {
        return Files.isRegularFile(dbFile(siteKey));
    }

    /**
     * 库文件体积（含 WAL 残留），配额按这个算才是真实占用
     */
    public long dbSizeBytes(String siteKey) {
        long total = 0L;
        for (Path file : dbSiblings(siteKey)) {
            try {
                if (Files.isRegularFile(file)) {
                    total += Files.size(file);
                }
            } catch (IOException e) {
                return total;
            }
        }
        return total;
    }

    public Path dbFile(String siteKey) {
        return siteProperties.siteDbFile(safeKey(siteKey));
    }

    /**
     * 站点被禁用或删除时放掉连接：sqlite 文件被占用时 Windows 上移不动，
     * 关掉之前先 checkpoint，把 -wal 里的内容落回主文件，回收目录里只留一个完整库
     */
    public void close(String siteKey) {
        String key = safeKey(siteKey);
        PoolHolder holder;
        synchronized (poolGuard) {
            holder = pools.remove(key);
        }
        if (holder == null) {
            return;
        }
        holder.closed = true;
        checkpoint(holder.pool, key);
        holder.pool.close();
        log.info("站点数据库连接池关闭: siteKey={}", key);
    }

    /**
     * 库文件（连同一侧的 -wal/-shm）一起进回收批次，与站点目录用同一批次号，找回时能对得上
     */
    public void trashDb(String siteKey, Path batchDir) {
        String key = safeKey(siteKey);
        close(key);
        List<Path> moved = new ArrayList<>();
        for (Path file : dbSiblings(key)) {
            if (!Files.isRegularFile(file)) {
                continue;
            }
            try {
                Files.createDirectories(batchDir);
                Path target = batchDir.resolve(file.getFileName());
                Files.move(file, target);
                moved.add(target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点数据库回收失败: " + file.getFileName(), e);
            }
        }
        if (!moved.isEmpty()) {
            log.info("站点数据库移入回收: siteKey={}, batch={}, files={}", key, batchDir, moved.size());
        }
    }

    /**
     * 站点删除失败时的反向操作：把 {@link #trashDb} 搬进批次目录的库文件搬回 {@code .db}。
     * 批次目录不存在或为空时什么也不做——此时还没有库文件被移走
     */
    public void restoreDb(String siteKey, Path batchDir) {
        String key = safeKey(siteKey);
        if (!Files.isDirectory(batchDir)) {
            return;
        }
        close(key);
        Path dbRoot = siteProperties.siteDbRoot();
        try (var stream = Files.list(batchDir)) {
            List<Path> files = stream.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                Files.createDirectories(dbRoot);
                Files.move(file, dbRoot.resolve(file.getFileName()));
            }
            if (!files.isEmpty()) {
                log.warn("站点数据库回滚完成: siteKey={}, files={}", key, files.size());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("站点数据库回滚失败: " + key, e);
        }
    }

    @PreDestroy
    public void closeAll() {
        List<String> keys;
        synchronized (poolGuard) {
            keys = new ArrayList<>(pools.keySet());
        }
        keys.forEach(this::close);
        if (!keys.isEmpty()) {
            log.info("站点数据库全部关闭: pools={}", keys.size());
        }
    }

    /**
     * 取池：命中就刷新访问时间，未命中在锁外建池后回填。
     * 建池要做文件 IO 与 schema 检查，不能放在全局锁里，否则一个慢站点会挡住其他站点的借连接
     */
    private PoolHolder acquire(String siteKey) {
        List<HikariDataSource> evicted = new ArrayList<>();
        PoolHolder holder;
        boolean create;
        synchronized (poolGuard) {
            sweepIdleLocked(evicted);
            PoolHolder existing = pools.get(siteKey);
            create = existing == null || existing.closed;
            holder = existing;
            if (!create) {
                existing.lastAccessMillis = System.currentTimeMillis();
            }
        }
        if (create) {
            HikariDataSource created = createPool(siteKey);
            synchronized (poolGuard) {
                PoolHolder current = pools.get(siteKey);
                if (current != null && !current.closed) {
                    // 并发建池：别人先放进去了，自己这份直接关掉
                    current.lastAccessMillis = System.currentTimeMillis();
                    evicted.add(created);
                    holder = current;
                } else {
                    holder = new PoolHolder(created);
                    pools.put(siteKey, holder);
                    evictLruLocked(evicted);
                    sweepIdleLocked(evicted);
                }
            }
        }
        closePools(evicted);
        return holder;
    }

    /**
     * 空闲超时的池直接关掉。暂停的站点（门禁/无人访问）没必要长期占着 SQLite 句柄
     */
    @Scheduled(fixedDelayString = "${rule.site.db-pool-idle-sweep-ms:300000}")
    public void sweepIdlePools() {
        List<HikariDataSource> evicted = new ArrayList<>();
        synchronized (poolGuard) {
            sweepIdleLocked(evicted);
        }
        closePools(evicted);
    }

    private void sweepIdleLocked(List<HikariDataSource> evicted) {
        long idleMillis = siteProperties.getDbIdleMinutes() * 60_000L;
        if (idleMillis <= 0) {
            return;
        }
        long deadline = System.currentTimeMillis() - idleMillis;
        Iterator<PoolHolder> iterator = pools.values().iterator();
        while (iterator.hasNext()) {
            PoolHolder holder = iterator.next();
            if (holder.lastAccessMillis > deadline || !holder.idle()) {
                continue;
            }
            iterator.remove();
            evicted(evicted, holder, "idle=" + ((System.currentTimeMillis() - holder.lastAccessMillis) / 60_000L) + "min");
        }
    }

    /**
     * 超过池数上限时按 LRU 淘汰。迭代顺序是访问顺序，从最久未用的一端开始找空闲池；
     * 全都在用就暂时超限，等下次借连接再收，绝不掐断正在执行的提交
     */
    private void evictLruLocked(List<HikariDataSource> evicted) {
        int max = siteProperties.getDbMaxPools();
        if (max <= 0) {
            return;
        }
        Iterator<PoolHolder> iterator = pools.values().iterator();
        while (pools.size() > max && iterator.hasNext()) {
            PoolHolder holder = iterator.next();
            if (!holder.idle()) {
                continue;
            }
            iterator.remove();
            evicted(evicted, holder, "lru");
        }
    }

    private void evicted(List<HikariDataSource> evicted, PoolHolder holder, String reason) {
        holder.closed = true;
        evicted.add(holder.pool);
        log.info("站点数据库连接池回收: reason={}, pools={}", reason, pools.size());
    }

    private void closePools(List<HikariDataSource> pools) {
        pools.forEach(HikariDataSource::close);
    }

    int activePoolCount() {
        synchronized (poolGuard) {
            return pools.size();
        }
    }

    private HikariDataSource createPool(String siteKey) {
        Path file = siteProperties.siteDbFile(siteKey);
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException e) {
            throw new UncheckedIOException("站点数据库目录创建失败", e);
        }
        boolean fresh = Files.notExists(file);
        HikariConfig config = new HikariConfig();
        config.setPoolName("site-db-" + siteKey);
        config.setJdbcUrl("jdbc:sqlite:" + file);
        // 1 条连接 = 每站点天然串行写；低频场景下多连接只会换成 sqlite 自己的写锁等待
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setIdleTimeout(60_000L);
        config.setMaxLifetime(600_000L);
        config.setConnectionTimeout(8_000L);
        config.setConnectionInitSql("PRAGMA busy_timeout=8000");
        HikariDataSource pool = new HikariDataSource(config);
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            // journal_mode=WAL 落在库文件上，只需在建库时设一次；设过之后崩溃恢复也只丢最后一条
            if (fresh) {
                statement.execute("PRAGMA journal_mode=WAL");
            }
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS site_record (
                      id INTEGER PRIMARY KEY AUTOINCREMENT,
                      form_key TEXT NOT NULL,
                      data TEXT NOT NULL,
                      visitor TEXT,
                      created_at TEXT NOT NULL,
                      ip TEXT,
                      ua TEXT,
                      device TEXT,
                      browser TEXT,
                      os TEXT,
                      referer TEXT
                    )""");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_site_record_form_time "
                    + "ON site_record(form_key, created_at)");
            migrate(statement);
            statement.execute("PRAGMA user_version=" + SCHEMA_VERSION);
        } catch (SQLException e) {
            pool.close();
            throw new IllegalStateException("站点数据库初始化失败: " + siteKey + "（" + message(e) + "）", e);
        }
        log.info("站点数据库就绪: siteKey={}, file={}, fresh={}", siteKey, file, fresh);
        return pool;
    }

    /**
     * 老库补列：v1 建的表没有来源列，直接 ALTER 加空列，历史数据不受影响
     */
    private void migrate(Statement statement) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (ResultSet set = statement.executeQuery("PRAGMA table_info(site_record)")) {
            while (set.next()) {
                columns.add(set.getString("name"));
            }
        }
        for (String column : CONTEXT_COLUMNS) {
            if (!columns.contains(column)) {
                statement.execute("ALTER TABLE site_record ADD COLUMN " + column + " TEXT");
                log.info("站点数据库补列: column={}", column);
            }
        }
    }

    private void checkpoint(HikariDataSource pool, String siteKey) {
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException e) {
            log.warn("站点数据库 checkpoint 失败: siteKey={}, cause={}", siteKey, message(e));
        }
    }

    /**
     * 主文件与 -wal/-shm 伴生文件；配额和回收都要带上它们，否则体积永远算少、回收目录里还会留残档
     */
    private List<Path> dbSiblings(String siteKey) {
        Path main = siteProperties.siteDbFile(siteKey);
        return List.of(main,
                main.resolveSibling(siteKey + ".sqlite-wal"),
                main.resolveSibling(siteKey + ".sqlite-shm"));
    }

    private String safeKey(String siteKey) {
        if (siteKey == null || !SITE_KEY_PATTERN.matcher(siteKey).matches()) {
            throw new IllegalArgumentException("站点标识不合法: " + siteKey);
        }
        return siteKey;
    }

    private String message(SQLException e) {
        String message = e.getMessage();
        return message == null ? e.getClass().getSimpleName() : message.replaceAll("\\s+", " ");
    }
}
