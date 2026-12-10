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

package cn.xjbpm.rule.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;
import org.springframework.scheduling.quartz.SpringBeanJobFactory;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;

/**
 * Quartz 使用 JDBC JobStore 集群模式：任务与触发器持久化到业务库，多实例由数据库锁互斥，
 * 重启不丢调度。表结构在首次启动时按 Quartz 官方 MySQL 脚本自动补齐（不使用会清表的
 * spring.quartz.initialize-schema=always）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class QuartzConfig {

    private static final String TABLE_PREFIX = "QRTZ_";
    private static final String SCHEMA_RESOURCE = "org/quartz/impl/jdbcjobstore/tables_mysql_innodb.sql";

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final ApplicationContext applicationContext;

    @Bean
    public SchedulerFactoryBean schedulerFactoryBean() {
        initializeSchemaIfNeeded();

        Properties props = new Properties();
        props.setProperty("org.quartz.scheduler.instanceName", "ruleEngineScheduler");
        props.setProperty("org.quartz.scheduler.instanceId", "AUTO");
        props.setProperty("org.quartz.scheduler.skipUpdateCheck", "true");
        props.setProperty("org.quartz.threadPool.class", "org.quartz.simpl.SimpleThreadPool");
        props.setProperty("org.quartz.threadPool.threadCount", "10");
        // 不显式指定 JobStoreTX：SchedulerFactoryBean 在设置了 DataSource 时会注入
        // LocalDataSourceJobStore，否则 JobStoreTX 会因拿不到数据源名而启动失败
        props.setProperty("org.quartz.jobStore.driverDelegateClass", "org.quartz.impl.jdbcjobstore.StdJDBCDelegate");
        props.setProperty("org.quartz.jobStore.tablePrefix", TABLE_PREFIX);
        props.setProperty("org.quartz.jobStore.isClustered", "true");
        props.setProperty("org.quartz.jobStore.clusterCheckinInterval", "15000");
        // MySQL 下先拿触发器行锁再取触发记录，降低集群并发触发时的死锁概率
        props.setProperty("org.quartz.jobStore.acquireTriggersWithinLock", "true");
        props.setProperty("org.quartz.jobStore.misfireThreshold", "60000");

        SpringBeanJobFactory jobFactory = new SpringBeanJobFactory();
        jobFactory.setApplicationContext(applicationContext);

        SchedulerFactoryBean factory = new SchedulerFactoryBean();
        factory.setDataSource(dataSource);
        factory.setQuartzProperties(props);
        factory.setJobFactory(jobFactory);
        factory.setWaitForJobsToCompleteOnShutdown(true);
        factory.setOverwriteExistingJobs(false);
        factory.setApplicationContextSchedulerContextKey("applicationContext");
        return factory;
    }

    /**
     * 仅当 QRTZ_LOCKS 不存在时创建全套表。已存在时完全跳过，避免覆盖集群中的调度数据。
     * 多实例同时首次启动时，先建成的实例会让后者的 CREATE 报 already exists，逐条忽略即可。
     */
    private void initializeSchemaIfNeeded() {
        if (quartzTablesExist()) {
            return;
        }
        log.info("未检测到 Quartz 表，开始初始化 JDBC JobStore 表结构");
        try (InputStream in = new ClassPathResource(SCHEMA_RESOURCE).getInputStream()) {
            String script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            StringBuilder cleaned = new StringBuilder();
            for (String line : script.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")
                        || trimmed.toUpperCase(Locale.ROOT).startsWith("DROP TABLE")) {
                    continue;
                }
                cleaned.append(line).append('\n');
            }
            for (String statement : cleaned.toString().split(";")) {
                if (statement.isBlank()) {
                    continue;
                }
                try {
                    jdbcTemplate.execute(statement);
                } catch (Exception e) {
                    if (!isAlreadyExists(e)) {
                        throw e;
                    }
                }
            }
            if (!quartzTablesExist()) {
                throw new IllegalStateException("Quartz 表结构初始化后仍未检测到 QRTZ_LOCKS");
            }
            log.info("Quartz JDBC JobStore 表结构初始化完成");
        } catch (Exception e) {
            throw new IllegalStateException("初始化 Quartz JDBC 表失败，无法启用集群调度", e);
        }
    }

    private boolean quartzTablesExist() {
        Integer existing = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name = 'QRTZ_LOCKS'", Integer.class);
        return existing != null && existing > 0;
    }

    private boolean isAlreadyExists(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.toLowerCase(Locale.ROOT).contains("already exists")) {
                return true;
            }
        }
        return false;
    }
}
