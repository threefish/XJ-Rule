/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import cn.xjbpm.rule.RuleEngineApplication;
import cn.xjbpm.rule.api.SystemConfigApi;
import cn.xjbpm.rule.properties.LlmProperties;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.vo.SysConfigVO;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置表集成测试：使用真实数据库（application.yml 中的数据源），不使用 H2 或 mock。
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "service.config-refresh-initial-delay-ms=3600000",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class SysConfigServiceIntegrationTest {

    private static final String KEY = "rule.site.max-files-per-site";

    @Autowired
    private SysConfigService sysConfigService;

    @Autowired
    private SiteProperties siteProperties;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private SystemConfigApi systemConfigApi;

    @Autowired
    private LlmProperties llmProperties;

    @Autowired
    private Environment environment;

    private String beforeRaw;

    @BeforeEach
    void rememberCurrentOverride() {
        beforeRaw = sysConfigService.snapshot().raw().get(KEY);
    }

    @AfterEach
    void restoreCurrentOverride() {
        sysConfigService.save(Collections.singletonMap(KEY, beforeRaw));
    }

    @Test
    void saveAppliesToBeanAndSnapshotImmediately() {
        int baseline = (Integer) sysConfigService.baseline().get(KEY);

        sysConfigService.save(Map.of(KEY, "3"));

        assertEquals(3, siteProperties.getMaxFilesPerSite());
        assertEquals(3, sysConfigService.getInt(KEY));
        assertEquals("3", sysConfigService.snapshot().raw().get(KEY));

        sysConfigService.save(Collections.singletonMap(KEY, null));

        assertEquals(baseline, siteProperties.getMaxFilesPerSite());
        assertEquals(baseline, sysConfigService.getInt(KEY));
    }

    @Test
    void invalidValueIsRejectedWithoutWriting() {
        sysConfigService.save(Map.of(KEY, "3"));

        assertThrows(IllegalArgumentException.class,
                () -> sysConfigService.save(Map.of(KEY, "-1")));

        assertEquals(3, siteProperties.getMaxFilesPerSite());
        assertEquals("3", sysConfigService.snapshot().raw().get(KEY));
    }

    @Test
    void unknownKeyIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> sysConfigService.save(Map.of("rule.site.not-exists", "1")));
    }

    @Test
    void saveBumpsSnapshotVersion() {
        long before = sysConfigService.snapshot().version();
        sysConfigService.save(Map.of(KEY, "7"));
        assertTrue(sysConfigService.snapshot().version() > before);
    }

    @Test
    void llmConfigOverrideAppliesImmediately() {
        String key = "service.llm.per-user-concurrent-chats";
        String beforeRaw = sysConfigService.snapshot().raw().get(key);
        try {
            sysConfigService.save(Map.of(key, "1"));
            assertEquals(1, llmProperties.getPerUserConcurrentChats());
            assertEquals(1, sysConfigService.getInt(key));
        } finally {
            sysConfigService.save(Collections.singletonMap(key, beforeRaw));
        }
        assertEquals(sysConfigService.baseline().get(key), llmProperties.getPerUserConcurrentChats());
    }

    @Test
    void newRuntimeKeysAreRegisteredWithMetadata() {
        Map<String, SysConfigVO.Item> items = systemConfigApi.config(null).getData().getItems().stream()
                .collect(Collectors.toMap(SysConfigVO.Item::getKey, Function.identity()));

        SysConfigVO.Item concurrentRuns = items.get("rule.agentx.max-concurrent-runs");
        assertNotNull(concurrentRuns, "agentx 分组未注册");
        assertEquals("INT", concurrentRuns.getType());
        assertEquals("agentx", concurrentRuns.getGroup());
        assertEquals(0, new BigDecimal("1").compareTo(concurrentRuns.getMin()));
        assertEquals(0, new BigDecimal("64").compareTo(concurrentRuns.getMax()));

        SysConfigVO.Item nodeAccess = items.get("rule.execution.node-access");
        assertNotNull(nodeAccess, "execution 分组未注册");
        assertEquals("ENUM", nodeAccess.getType());
        assertTrue(nodeAccess.getEnumValues().containsAll(
                List.of("RESTRICTED", "ALLOWLIST", "UNRESTRICTED")));

        assertEquals("CSV", items.get("rule.execution.allowlist").getType());
        assertEquals("BOOLEAN", items.get("rule.site.data-enabled").getType());
        assertEquals("BOOLEAN", items.get("rule.knowledge.recovery.enabled").getType());
        assertEquals("BOOLEAN", items.get("rule.mcp.heartbeat.enabled").getType());
        assertEquals("INT", items.get("rule.plugin.zip-max-entry-kb").getType());
        assertEquals("INT", items.get("rule.auth.captcha-ttl-seconds").getType());
        assertEquals("auth", items.get("rule.auth.force-password-change-on-first-login").getGroup());
        assertEquals("BOOLEAN", items.get("rule.auth.force-password-change-on-first-login").getType());
        assertEquals("DECIMAL", items.get("rule.agentx.compaction.ratio").getType());
        assertEquals("BOOLEAN", items.get("rule.agentx.compaction.enabled").getType());
    }

    @Test
    void llmKeysAreSplitIntoFunctionalGroups() {
        Map<String, SysConfigVO.Item> items = systemConfigApi.config(null).getData().getItems().stream()
                .collect(Collectors.toMap(SysConfigVO.Item::getKey, Function.identity()));

        assertEquals("llm-quota", items.get("service.llm.daily-token-budget").getGroup());
        assertEquals("llm-runtime", items.get("service.llm.connect-timeout-seconds").getGroup());

        Map<String, Long> counts = items.values().stream()
                .filter(item -> item.getGroup() != null && item.getGroup().startsWith("llm-"))
                .collect(Collectors.groupingBy(SysConfigVO.Item::getGroup, Collectors.counting()));
        assertEquals(Map.of("llm-quota", 14L, "llm-runtime", 3L), counts);
    }

    @Test
    void channelAndGeneralKeysAreRegistered() {
        Map<String, SysConfigVO.Item> items = systemConfigApi.config(null).getData().getItems().stream()
                .collect(Collectors.toMap(SysConfigVO.Item::getKey, Function.identity()));

        assertEquals("general", items.get("rule.baseUrl").getGroup());
        assertEquals("STRING", items.get("rule.baseUrl").getType());
        assertEquals("channel", items.get("rule.channel.echo-mode").getGroup());
        assertEquals("BOOLEAN", items.get("rule.channel.echo-mode").getType());
        assertEquals("INT", items.get("rule.channel.wecom-aibot.max-markdown-bytes").getType());
        assertEquals("site", items.get("rule.site.max-video-size-kb").getGroup());

        Map<String, Long> counts = items.values().stream()
                .filter(item -> "general".equals(item.getGroup()) || "channel".equals(item.getGroup()))
                .collect(Collectors.groupingBy(SysConfigVO.Item::getGroup, Collectors.counting()));
        assertEquals(Map.of("general", 1L, "channel", 11L), counts);
    }

    @Test
    void numericBoundsStayReasonable() {
        Map<String, SysConfigVO.Item> items = systemConfigApi.config(null).getData().getItems().stream()
                .collect(Collectors.toMap(SysConfigVO.Item::getKey, Function.identity()));

        assertEquals(0, new BigDecimal("120").compareTo(
                items.get("service.llm.connect-timeout-seconds").getMax()));
        assertEquals(0, new BigDecimal("900").compareTo(
                items.get("service.llm.request-timeout-seconds").getMax()));
        assertEquals(0, new BigDecimal("600").compareTo(
                items.get("rule.auth.captcha-ttl-seconds").getMax()));
        assertEquals(0, new BigDecimal("3600").compareTo(
                items.get("rule.mcp.breaker-seconds").getMax()));
    }

    @Test
    void seedFileIsImportedIntoEnvironment() {
        assertEquals("after-failures", environment.getProperty("rule.auth.captcha-mode"));
        assertEquals("true", environment.getProperty("rule.auth.force-password-change-on-first-login"));
        assertEquals("RESTRICTED", environment.getProperty("rule.execution.node-access"));
    }

    @Test
    void dropdownOptionsComeFromBackend() {        Map<String, List<SysConfigVO.Option>> options = systemConfigApi.configOptions().getData();

        List<SysConfigVO.Option> zones = options.get("service.llm.usage-timezone");
        assertNotNull(zones);
        assertTrue(zones.stream().anyMatch(option ->
                "Asia/Shanghai".equals(option.value()) && option.label().contains("UTC+08:00")));

        List<SysConfigVO.Option> captcha = options.get("rule.auth.captcha-mode");
        assertEquals(3, captcha.size());
        assertTrue(captcha.stream().anyMatch(option ->
                "after-failures".equals(option.value()) && "连续失败后要求".equals(option.label())));
    }

    @Test
    void readsAndListViewDoNotPrepareStatements() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        for (int i = 0; i < 100; i++) {
            sysConfigService.getInt(KEY);
            sysConfigService.snapshot();
        }
        for (int i = 0; i < 50; i++) {
            systemConfigApi.config(null);
        }

        assertEquals(0, statistics.getPrepareStatementCount(),
                "读配置不允许访问数据库");
    }
}
