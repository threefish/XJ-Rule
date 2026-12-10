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

import cn.xjbpm.rule.repository.PluginRepository;
import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.vo.PluginVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 数组型插件配置（多实例行 + 行内 secret）回归测试。
 */
class PluginConfigServiceTest {

    private static final String SCHEMA = """
            {
              "properties": {
                "instances": {
                  "type": "array",
                  "itemKey": "name",
                  "maxItems": 3,
                  "items": {
                    "properties": {
                      "name": {"type": "string"},
                      "url": {"type": "string"},
                      "token": {"type": "string", "secret": true},
                      "allowTrigger": {"type": "boolean", "default": false}
                    },
                    "required": ["name", "url", "token"]
                  }
                },
                "defaultInstance": {"type": "string"}
              },
              "required": ["instances"]
            }
            """;

    private final PluginRepository repository = mock(PluginRepository.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PluginConfigService service = new PluginConfigService(repository, objectMapper);

    @Test
    void arrayRowsHideSecretsButReportThemAsConfigured() {
        PluginEntity entity = entity(null);

        service.mergeAndStore(entity, Map.of("instances", List.of(row(null, "prod", "tok-secret-123"))), null);

        PluginVO.ConfigDetail detail = service.view(entity);
        List<?> rows = (List<?>) detail.getValues().get("instances");
        assertEquals(1, rows.size());
        Map<?, ?> visible = (Map<?, ?>) rows.get(0);
        assertEquals("prod", visible.get("name"));
        assertEquals("https://jenkins.example.com", visible.get("url"));
        assertEquals(Boolean.FALSE, visible.get("allowTrigger"));
        assertNull(visible.get("token"));

        String rowId = String.valueOf(visible.get("_id"));
        assertEquals(List.of("instances/" + rowId + "/token"), detail.getSecretPaths());
        assertTrue(detail.isReady());
        assertTrue(detail.getMissingRequired().isEmpty());
    }

    @Test
    void blankRowSecretKeepsStoredTokenEvenAfterRename() {
        PluginEntity entity = entity(null);
        service.mergeAndStore(entity, Map.of("instances", List.of(row(null, "prod", "tok-secret-123"))), null);
        String rowId = rowId(entity);

        Map<String, Object> renamed = row(rowId, "prod-renamed", "");
        service.mergeAndStore(entity, Map.of("instances", List.of(renamed)), null);

        List<?> stored = storedRows(entity);
        assertEquals(1, stored.size());
        Map<?, ?> storedRow = (Map<?, ?>) stored.get(0);
        assertEquals(rowId, storedRow.get("_id"));
        assertEquals("prod-renamed", storedRow.get("name"));
        assertEquals("tok-secret-123", storedRow.get("token"));

        PluginVO.ConfigDetail detail = service.view(entity);
        Map<?, ?> visible = (Map<?, ?>) ((List<?>) detail.getValues().get("instances")).get(0);
        assertEquals("prod-renamed", visible.get("name"));
        assertNull(visible.get("token"));
        assertEquals(List.of("instances/" + rowId + "/token"), detail.getSecretPaths());
    }

    @Test
    void omittedRowsAreDeletedAndRowCapIsEnforced() {
        PluginEntity entity = entity(null);
        service.mergeAndStore(entity, Map.of("instances", List.of(
                row(null, "prod", "tok-secret-123"),
                row(null, "test", "tok-secret-456"))), null);
        assertEquals(2, storedRows(entity).size());

        service.mergeAndStore(entity, Map.of("instances", List.of(row(null, "test", ""))), null);
        List<?> stored = storedRows(entity);
        assertEquals(1, stored.size());
        assertEquals("test", ((Map<?, ?>) stored.get(0)).get("name"));
        assertEquals("tok-secret-456", ((Map<?, ?>) stored.get(0)).get("token"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.mergeAndStore(entity, Map.of("instances", List.of(
                        row(null, "a", "t1"),
                        row(null, "b", "t2"),
                        row(null, "c", "t3"),
                        row(null, "d", "t4"))), null));
        assertTrue(error.getMessage().contains("最多 3 行"));
    }

    @Test
    void missingRowFieldsAreReportedPerRow() {
        PluginEntity entity = entity(null);

        service.mergeAndStore(entity, Map.of("instances", List.of(row(null, "prod", ""))), null);

        PluginVO.ConfigDetail detail = service.view(entity);
        assertFalse(detail.isReady());
        assertEquals(List.of("instances[prod].token"), detail.getMissingRequired());
    }

    @Test
    void legacyTextConfigIsIgnoredAndPruned() throws Exception {
        PluginEntity entity = entity(envelope(Map.of(
                "instances", "prod | https://jenkins.example.com | ci | false",
                "tokens", "prod | tok-secret-123")));

        PluginVO.ConfigDetail detail = service.view(entity);
        assertNull(detail.getValues().get("instances"));
        assertEquals(List.of("instances"), detail.getMissingRequired());

        service.mergeAndStore(entity, Map.of("defaultInstance", "prod"), null);

        Map<String, Object> stored = objectMapper.readValue(entity.getConfigData(),
                new TypeReference<Map<String, Object>>() {
                });
        Map<?, ?> values = (Map<?, ?>) stored.get("values");
        assertNotNull(values);
        assertFalse(values.containsKey("tokens"));
        assertFalse(values.containsKey("instances"));
        assertEquals("prod", values.get("defaultInstance"));
    }

    @Test
    void runtimeSecretsCoverRowTokensForRedaction() {
        PluginEntity entity = entity(null);
        service.mergeAndStore(entity, Map.of("instances", List.of(row(null, "prod", "tok-secret-123"))), null);

        PluginRuntimeConfig runtime = service.runtime(entity);
        assertTrue(runtime.secretValues().contains("tok-secret-123"));
        assertEquals("token=***", runtime.redact("token=tok-secret-123"));
        assertTrue(runtime.ready());
    }

    @Test
    void arraySchemaRequiresItemKeyAndRejectsNestedArrays() {
        String missingItemKey = """
                {"properties": {"items2": {"type": "array", "items": {"properties": {
                  "name": {"type": "string"}}}}}}
                """;
        IllegalArgumentException noKey = assertThrows(IllegalArgumentException.class,
                () -> service.parseSchema(missingItemKey));
        assertTrue(noKey.getMessage().contains("itemKey"));

        String nested = """
                {"properties": {"rows": {"type": "array", "itemKey": "name", "items": {"properties": {
                  "name": {"type": "string"},
                  "inner": {"type": "array", "itemKey": "id", "items": {"properties": {
                    "id": {"type": "string"}}}}}}}}}
                """;
        IllegalArgumentException nestedError = assertThrows(IllegalArgumentException.class,
                () -> service.parseSchema(nested));
        assertTrue(nestedError.getMessage().contains("嵌套数组"));
    }

    private PluginEntity entity(String configData) {
        PluginEntity entity = new PluginEntity();
        entity.setId(1L);
        entity.setPluginKey("jenkins");
        entity.setVersion("1.1.0");
        entity.setConfigSchema(SCHEMA);
        entity.setConfigData(configData);
        when(repository.findByPluginKey("jenkins")).thenReturn(Optional.of(entity));
        when(repository.save(any(PluginEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return entity;
    }

    private Map<String, Object> row(String id, String name, String token) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (id != null) {
            row.put("_id", id);
        }
        row.put("name", name);
        row.put("url", "https://jenkins.example.com");
        row.put("token", token);
        row.put("allowTrigger", false);
        return row;
    }

    private String rowId(PluginEntity entity) {
        PluginVO.ConfigDetail detail = service.view(entity);
        return String.valueOf(((Map<?, ?>) ((List<?>) detail.getValues().get("instances")).get(0)).get("_id"));
    }

    private List<?> storedRows(PluginEntity entity) {
        PluginRuntimeConfig runtime = service.runtime(entity);
        Object rows = runtime.values().get("instances");
        return rows instanceof List<?> list ? list : new ArrayList<>();
    }

    private String envelope(Map<String, Object> values) throws Exception {
        return objectMapper.writeValueAsString(Map.of("v", 1, "values", values));
    }
}
