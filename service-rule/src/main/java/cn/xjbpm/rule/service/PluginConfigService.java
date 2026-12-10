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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.PluginRepository;
import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.vo.PluginVO;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 插件配置：schema 校验、值合并、加密落库与运行时缓存。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
public class PluginConfigService {

    private static final int SECRET_REDACT_MIN_LENGTH = 6;
    private static final Set<String> SCALAR_TYPES = Set.of("string", "integer", "number", "boolean");
    private static final String TYPE_ARRAY = "array";
    private static final int MAX_ARRAY_ITEMS = 50;
    private static final int CONFIG_VERSION = 1;

    private final PluginRepository pluginRepository;
    private final ObjectMapper objectMapper;

    private final Map<String, PluginRuntimeConfig> runtimeCache = new ConcurrentHashMap<>();
    private final Map<String, Object> writeLocks = new ConcurrentHashMap<>();

    public PluginConfigService(PluginRepository pluginRepository, ObjectMapper objectMapper) {
        this.pluginRepository = pluginRepository;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> parseSchema(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> schema = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
            if (schema == null) {
                return Map.of();
            }
            validateSchema(schema);
            return schema;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("插件配置声明不是合法 JSON: " + e.getMessage());
        }
    }

    public void validateSchema(Map<String, Object> schema) {
        if (schema == null || schema.isEmpty()) {
            return;
        }
        Object propertiesRaw = schema.get("properties");
        if (!(propertiesRaw instanceof Map<?, ?> properties)) {
            throw new IllegalArgumentException("config.properties 必须是对象");
        }
        if (schema.get("required") != null && !(schema.get("required") instanceof List<?>)) {
            throw new IllegalArgumentException("config.required 必须是数组");
        }
        for (Object requiredKey : required(schema)) {
            if (!(requiredKey instanceof String key)) {
                throw new IllegalArgumentException("config.required 只能包含字符串");
            }
            if (!properties.containsKey(key)) {
                throw new IllegalArgumentException("config.required 中的 " + key + " 未在 properties 中声明");
            }
        }
        for (Map.Entry<?, ?> entry : properties.entrySet()) {
            if (!(entry.getKey() instanceof String name) || !(entry.getValue() instanceof Map<?, ?> rawProperty)) {
                throw new IllegalArgumentException("config.properties 的每一项必须是对象");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> property = (Map<String, Object>) rawProperty;
            validateProperty(name, property, false);
        }
    }

    private void validateProperty(String name, Map<String, Object> property, boolean nested) {
        String type = propertyType(property);
        if (TYPE_ARRAY.equals(type)) {
            if (nested) {
                throw new IllegalArgumentException("配置项 " + name + " 不支持嵌套数组");
            }
            validateArrayProperty(name, property);
            return;
        }
        if (!SCALAR_TYPES.contains(type)) {
            throw new IllegalArgumentException("配置项 " + name + " 的 type 不支持: " + type);
        }
        if (property.get("secret") != null && !(property.get("secret") instanceof Boolean)) {
            throw new IllegalArgumentException("配置项 " + name + " 的 secret 必须是布尔值");
        }
        Object defaultValue = property.get("default");
        if (defaultValue != null) {
            if (isSecret(property)) {
                throw new IllegalArgumentException("secret 配置项 " + name + " 不允许声明默认值");
            }
            checkType(name, type, defaultValue);
            Object enumRaw = property.get("enum");
            if (enumRaw instanceof List<?> enumValues && !enumValues.contains(defaultValue)) {
                throw new IllegalArgumentException("配置项 " + name + " 的默认值不在 enum 范围内");
            }
        }
        if (property.get("enum") != null) {
            if (!"string".equals(type) || !(property.get("enum") instanceof List<?>)) {
                throw new IllegalArgumentException("配置项 " + name + " 的 enum 仅支持字符串数组");
            }
        }
        if ((property.get("minimum") != null && !(property.get("minimum") instanceof Number))
                || (property.get("maximum") != null && !(property.get("maximum") instanceof Number))) {
            throw new IllegalArgumentException("配置项 " + name + " 的 minimum/maximum 必须是数字");
        }
    }

    @SuppressWarnings("unchecked")
    private void validateArrayProperty(String name, Map<String, Object> property) {
        if (isSecret(property)) {
            throw new IllegalArgumentException("数组配置项 " + name + " 不支持 secret，请把 secret 声明在某一列上");
        }
        if (property.get("default") != null) {
            throw new IllegalArgumentException("数组配置项 " + name + " 不支持默认值");
        }
        if (!(property.get("items") instanceof Map<?, ?> rawItems)) {
            throw new IllegalArgumentException("数组配置项 " + name + " 必须声明 items.properties");
        }
        Map<String, Object> items = (Map<String, Object>) rawItems;
        if (!(items.get("properties") instanceof Map<?, ?> rawProperties) || rawProperties.isEmpty()) {
            throw new IllegalArgumentException("数组配置项 " + name + ".items.properties 不能为空");
        }
        Map<String, Map<String, Object>> declaredItems = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawProperties.entrySet()) {
            if (!(entry.getKey() instanceof String field) || !(entry.getValue() instanceof Map<?, ?> rawField)) {
                throw new IllegalArgumentException("数组配置项 " + name + ".items.properties 的每一列必须是对象");
            }
            Map<String, Object> fieldProperty = (Map<String, Object>) rawField;
            if ("_id".equals(entry.getKey())) {
                throw new IllegalArgumentException("数组配置项 " + name + " 的列名不能为 _id（保留给行标识）");
            }
            validateProperty(name + "." + field, fieldProperty, true);
            declaredItems.put(field, fieldProperty);
        }
        if (items.get("required") != null && !(items.get("required") instanceof List<?>)) {
            throw new IllegalArgumentException("数组配置项 " + name + ".items.required 必须是数组");
        }
        for (Object requiredField : itemRequired(property)) {
            if (!(requiredField instanceof String field)) {
                throw new IllegalArgumentException("数组配置项 " + name + ".items.required 只能包含字符串");
            }
            if (!declaredItems.containsKey(field)) {
                throw new IllegalArgumentException("数组配置项 " + name + ".items.required 中的 " + field
                        + " 未在 properties 中声明");
            }
        }
        Object itemKey = property.get("itemKey");
        if (!(itemKey instanceof String key) || key.isBlank()) {
            throw new IllegalArgumentException("数组配置项 " + name + " 必须声明 itemKey（行标识列的字段名）");
        }
        Map<String, Object> keyProperty = declaredItems.get(key);
        if (keyProperty == null) {
            throw new IllegalArgumentException("数组配置项 " + name + ".itemKey 指向的 " + key + " 未在 properties 中声明");
        }
        if (!"string".equals(propertyType(keyProperty)) || isSecret(keyProperty)) {
            throw new IllegalArgumentException("数组配置项 " + name + ".itemKey 必须指向非 secret 的字符串列");
        }
        if (property.get("maxItems") != null && !(property.get("maxItems") instanceof Number)) {
            throw new IllegalArgumentException("数组配置项 " + name + " 的 maxItems 必须是数字");
        }
        if (maxItems(property) > MAX_ARRAY_ITEMS) {
            throw new IllegalArgumentException("数组配置项 " + name + " 的 maxItems 不能超过 " + MAX_ARRAY_ITEMS);
        }
    }

    public PluginRuntimeConfig runtime(PluginEntity entity) {
        if (entity == null) {
            return PluginRuntimeConfig.empty();
        }
        return buildRuntime(entity);
    }

    public PluginRuntimeConfig runtime(String pluginKey) {
        return runtimeCache.computeIfAbsent(pluginKey, key -> pluginRepository.findByPluginKey(key)
                .map(this::buildRuntime)
                .orElseGet(PluginRuntimeConfig::empty));
    }

    public void refresh(PluginEntity entity) {
        if (entity != null && StringUtils.hasText(entity.getPluginKey())) {
            runtimeCache.put(entity.getPluginKey(), buildRuntime(entity));
        }
    }

    public void refresh(String pluginKey) {
        if (!StringUtils.hasText(pluginKey)) {
            return;
        }
        pluginRepository.findByPluginKey(pluginKey)
                .ifPresentOrElse(this::refresh, () -> runtimeCache.remove(pluginKey));
    }

    public void evict(String pluginKey) {
        if (StringUtils.hasText(pluginKey)) {
            runtimeCache.remove(pluginKey);
        }
    }

    public PluginVO.ConfigDetail view(PluginEntity entity) {
        Map<String, Object> schema = parseSchemaQuietly(entity);
        Map<String, Object> stored = storedValues(entity);
        Map<String, Object> values = resolved(schema, stored);

        Map<String, Object> visibleValues = new LinkedHashMap<>();
        List<String> configuredKeys = new ArrayList<>();
        List<String> secretPaths = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : properties(schema).entrySet()) {
            String key = entry.getKey();
            Map<String, Object> property = entry.getValue();
            if (isSecret(property)) {
                if (hasValue(stored.get(key))) {
                    configuredKeys.add(key);
                }
            } else if (TYPE_ARRAY.equals(propertyType(property))) {
                if (values.get(key) != null) {
                    visibleValues.put(key, visibleRows(key, property, values.get(key), secretPaths));
                }
            } else if (values.get(key) != null) {
                visibleValues.put(key, values.get(key));
            }
        }

        List<String> missing = missingRequired(schema, values);
        PluginVO.ConfigDetail detail = new PluginVO.ConfigDetail();
        detail.setPluginKey(entity.getPluginKey());
        detail.setSchema(schema);
        detail.setValues(visibleValues);
        detail.setConfiguredKeys(configuredKeys);
        detail.setSecretPaths(secretPaths);
        detail.setMissingRequired(missing);
        detail.setReady(missing.isEmpty());
        return detail;
    }

    public void mergeAndStore(PluginEntity entity, Map<String, Object> values, List<String> clearKeys) {
        if (entity == null || !StringUtils.hasText(entity.getPluginKey())) {
            throw new IllegalArgumentException("插件不存在");
        }
        String pluginKey = entity.getPluginKey();
        Object lock = writeLocks.computeIfAbsent(pluginKey, key -> new Object());
        synchronized (lock) {
            PluginEntity current = pluginRepository.findByPluginKey(pluginKey)
                    .orElseThrow(() -> new IllegalArgumentException("插件不存在: " + pluginKey));
            Map<String, Object> schema = parseSchema(current.getConfigSchema());
            Map<String, Map<String, Object>> declared = properties(schema);
            Map<String, Object> stored = storedValues(current);

            if (clearKeys != null) {
                for (String clearKey : clearKeys) {
                    if (StringUtils.hasText(clearKey)) {
                        stored.remove(clearKey);
                    }
                }
            }

            // 配置声明是唯一事实来源：丢弃已不再声明的旧值（例如插件改版后废弃的字段），
            // 以及类型已从文本改为数组后遗留的旧文本值
            if (!declared.isEmpty()) {
                stored.keySet().retainAll(declared.keySet());
                stored.entrySet().removeIf(entry -> {
                    Map<String, Object> property = declared.get(entry.getKey());
                    return property != null && TYPE_ARRAY.equals(propertyType(property))
                            && !(entry.getValue() instanceof List<?>);
                });
            }

            if (values != null) {
                for (Map.Entry<String, Object> entry : values.entrySet()) {
                    String key = entry.getKey();
                    Map<String, Object> property = declared.get(key);
                    if (property == null) {
                        throw new IllegalArgumentException("未知配置项: " + key);
                    }
                    Object raw = entry.getValue();
                    if (TYPE_ARRAY.equals(propertyType(property))) {
                        stored.put(key, mergeArray(key, property, raw, stored.get(key)));
                        continue;
                    }
                    if (raw == null || (raw instanceof String text && text.isBlank())) {
                        // secret 留空表示不修改；字符串允许显式清空；其余类型留空视为不修改
                        if (isSecret(property) || !"string".equals(propertyType(property))) {
                            continue;
                        }
                        stored.put(key, "");
                        continue;
                    }
                    stored.put(key, coerce(key, property, raw));
                }
            }

            // 允许保存不完整的配置（例如刚清除了一个必填 secret），缺失项由执行器拦截并提示补全
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("v", CONFIG_VERSION);
            envelope.put("values", stored);
            try {
                current.setConfigData(objectMapper.writeValueAsString(envelope));
            } catch (Exception e) {
                throw new IllegalArgumentException("保存插件配置失败: " + e.getMessage());
            }
            PluginEntity saved = pluginRepository.save(current);
            runtimeCache.put(pluginKey, buildRuntime(saved));
        }
    }

    private List<Map<String, Object>> visibleRows(String arrayKey, Map<String, Object> property,
                                                  Object raw, List<String> secretPaths) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (!(raw instanceof List<?> list)) {
            return rows;
        }
        Map<String, Map<String, Object>> items = itemProperties(property);
        int index = 0;
        for (Object element : list) {
            index++;
            if (!(element instanceof Map<?, ?> rawRow)) {
                continue;
            }
            String rowId = rawRow.get("_id") instanceof String text && !text.isBlank() ? text : "r" + index;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", rowId);
            for (Map.Entry<String, Map<String, Object>> entry : items.entrySet()) {
                String field = entry.getKey();
                Map<String, Object> fieldProperty = entry.getValue();
                if (isSecret(fieldProperty)) {
                    if (hasValue(rawRow.get(field))) {
                        secretPaths.add(arrayKey + "/" + rowId + "/" + field);
                    }
                    continue;
                }
                Object value = rawRow.containsKey(field) ? rawRow.get(field) : fieldProperty.get("default");
                if (value != null) {
                    row.put(field, value);
                }
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * 数组行合并：行内 secret 留空表示沿用该行原值；未提交的行视为删除。
     * 行身份优先按 _id 匹配（支持改名），其次按 itemKey 值匹配。
     */
    private List<Map<String, Object>> mergeArray(String key, Map<String, Object> property, Object raw,
                                                 Object storedValue) {
        if (!(raw instanceof List<?> incoming)) {
            throw new IllegalArgumentException("配置项 " + key + " 必须是数组");
        }
        int max = maxItems(property);
        if (incoming.size() > max) {
            throw new IllegalArgumentException("配置项 " + key + " 最多 " + max + " 行");
        }
        Map<String, Map<String, Object>> items = itemProperties(property);
        String itemKey = itemKeyOf(property);
        List<Map<String, Object>> available = existingRows(storedValue);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Integer> identities = new LinkedHashMap<>();
        int index = 0;
        for (Object element : incoming) {
            index++;
            if (!(element instanceof Map<?, ?> rawRow)) {
                throw new IllegalArgumentException("配置项 " + key + " 第 " + index + " 行必须是对象");
            }
            for (Object provided : rawRow.keySet()) {
                if (!"_id".equals(provided) && !items.containsKey(provided)) {
                    throw new IllegalArgumentException("配置项 " + key + " 第 " + index + " 行存在未知字段: " + provided);
                }
            }
            Map<String, Object> base = matchRow(available, rawRow, itemKey);
            if (base != null) {
                available.remove(base);
            }
            String baseId = base == null ? null : stringValue(base.get("_id"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", baseId != null ? baseId : newRowId());
            for (Map.Entry<String, Map<String, Object>> entry : items.entrySet()) {
                String field = entry.getKey();
                Map<String, Object> fieldProperty = entry.getValue();
                Object value = rawRow.get(field);
                boolean blank = value == null || (value instanceof String text && text.isBlank());
                if (isSecret(fieldProperty)) {
                    if (blank) {
                        if (base != null && base.get(field) != null) {
                            row.put(field, base.get(field));
                        }
                        continue;
                    }
                    row.put(field, coerce(key + "." + field, fieldProperty, value));
                    continue;
                }
                if (blank) {
                    if (base != null && base.get(field) != null && !"string".equals(propertyType(fieldProperty))) {
                        row.put(field, base.get(field));
                    } else if (fieldProperty.get("default") != null) {
                        row.put(field, fieldProperty.get("default"));
                    } else if ("string".equals(propertyType(fieldProperty))) {
                        row.put(field, "");
                    } else if ("boolean".equals(propertyType(fieldProperty))) {
                        row.put(field, false);
                    }
                    continue;
                }
                row.put(field, coerce(key + "." + field, fieldProperty, value));
            }
            String identity = itemKey == null ? null : stringValue(row.get(itemKey));
            if (identity == null) {
                throw new IllegalArgumentException("配置项 " + key + " 第 " + index + " 行的 " + itemKey + " 不能为空");
            }
            if (identities.putIfAbsent(identity, index) != null) {
                throw new IllegalArgumentException("配置项 " + key + " 中存在重复的 " + itemKey + ": " + identity);
            }
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> matchRow(List<Map<String, Object>> available, Map<?, ?> rawRow, String itemKey) {
        Object rawId = rawRow.get("_id");
        if (rawId instanceof String id && !id.isBlank()) {
            for (Map<String, Object> candidate : available) {
                if (id.equals(candidate.get("_id"))) {
                    return candidate;
                }
            }
        }
        if (itemKey != null) {
            String identity = stringValue(rawRow.get(itemKey));
            if (identity != null) {
                for (Map<String, Object> candidate : available) {
                    if (identity.equals(stringValue(candidate.get(itemKey)))) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> existingRows(Object storedValue) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (storedValue instanceof List<?> list) {
            for (Object element : list) {
                if (element instanceof Map<?, ?> row) {
                    rows.add((Map<String, Object>) row);
                }
            }
        }
        return rows;
    }

    private PluginRuntimeConfig buildRuntime(PluginEntity entity) {
        Map<String, Object> schema = parseSchemaQuietly(entity);
        Map<String, Object> values = resolved(schema, storedValues(entity));
        List<String> missing = missingRequired(schema, values);
        List<String> secrets = secretValues(schema, values);
        return new PluginRuntimeConfig(Collections.unmodifiableMap(values), List.copyOf(missing), List.copyOf(secrets));
    }

    private Map<String, Object> parseSchemaQuietly(PluginEntity entity) {
        try {
            return parseSchema(entity == null ? null : entity.getConfigSchema());
        } catch (Exception e) {
            log.warn("插件 {} 的配置声明无效，按无配置处理: {}", entity == null ? null : entity.getPluginKey(), e.getMessage());
            return Map.of();
        }
    }

    private Map<String, Object> resolved(Map<String, Object> schema, Map<String, Object> stored) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : properties(schema).entrySet()) {
            String key = entry.getKey();
            Map<String, Object> property = entry.getValue();
            Object storedValue = stored.get(key);
            if (TYPE_ARRAY.equals(propertyType(property))) {
                // 旧版文本值（非数组）视为未配置，避免把字符串当行列表使用
                if (storedValue instanceof List<?>) {
                    values.put(key, storedValue);
                }
                continue;
            }
            if (stored.containsKey(key)) {
                values.put(key, storedValue);
            } else if (property.get("default") != null) {
                values.put(key, property.get("default"));
            }
        }
        return values;
    }

    public Map<String, Object> storedValues(PluginEntity entity) {
        Map<String, Object> stored = new LinkedHashMap<>();
        String raw = entity == null ? null : entity.getConfigData();
        if (!StringUtils.hasText(raw)) {
            return stored;
        }
        try {
            Map<String, Object> envelope = objectMapper.readValue(raw, new TypeReference<Map<String, Object>>() {
            });
            Object values = envelope.get("values");
            if (values instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() instanceof String key) {
                        stored.put(key, entry.getValue());
                    }
                }
            }
        } catch (Exception e) {
            log.warn("解析插件 {} 的配置失败（可能是加密密钥已变更）: {}",
                    entity == null ? null : entity.getPluginKey(), e.getMessage());
        }
        return stored;
    }

    public List<String> missingRequired(Map<String, Object> schema, Map<String, Object> values) {
        List<String> missing = new ArrayList<>();
        Map<String, Map<String, Object>> declared = properties(schema);
        for (Object requiredKey : required(schema)) {
            String key = String.valueOf(requiredKey);
            Map<String, Object> property = declared.get(key);
            if (property != null && TYPE_ARRAY.equals(propertyType(property))) {
                List<?> rows = values.get(key) instanceof List<?> list ? list : List.of();
                if (rows.isEmpty()) {
                    missing.add(key);
                    continue;
                }
                Map<String, Map<String, Object>> itemProperties = itemProperties(property);
                String itemKey = itemKeyOf(property);
                int index = 0;
                for (Object element : rows) {
                    index++;
                    if (!(element instanceof Map<?, ?> row)) {
                        continue;
                    }
                    String identity = itemKey == null ? null : stringValue(row.get(itemKey));
                    String label = identity != null ? identity : "#" + index;
                    for (Object requiredField : itemRequired(property)) {
                        String field = String.valueOf(requiredField);
                        if (itemProperties.containsKey(field) && !hasValue(row.get(field))) {
                            missing.add(key + "[" + label + "]." + field);
                        }
                    }
                }
                continue;
            }
            if (!hasValue(values.get(key))) {
                missing.add(key);
            }
        }
        return missing;
    }

    private List<String> secretValues(Map<String, Object> schema, Map<String, Object> values) {
        Set<String> secrets = new LinkedHashSet<>();
        for (Map.Entry<String, Map<String, Object>> entry : properties(schema).entrySet()) {
            Map<String, Object> property = entry.getValue();
            Object value = values.get(entry.getKey());
            if (value == null) {
                continue;
            }
            if (TYPE_ARRAY.equals(propertyType(property))) {
                Map<String, Map<String, Object>> items = itemProperties(property);
                if (value instanceof List<?> rows) {
                    for (Object element : rows) {
                        if (!(element instanceof Map<?, ?> row)) {
                            continue;
                        }
                        for (Map.Entry<String, Map<String, Object>> item : items.entrySet()) {
                            if (isSecret(item.getValue()) && hasValue(row.get(item.getKey()))) {
                                addSecret(secrets, row.get(item.getKey()));
                            }
                        }
                    }
                }
                continue;
            }
            if (isSecret(property)) {
                addSecret(secrets, value);
            }
        }
        List<String> result = new ArrayList<>(secrets);
        result.sort(Comparator.comparingInt(String::length).reversed());
        return result;
    }

    private void addSecret(Set<String> secrets, Object value) {
        if (value == null) {
            return;
        }
        String text = String.valueOf(value);
        if (text.length() >= SECRET_REDACT_MIN_LENGTH) {
            secrets.add(text);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> properties(Map<String, Object> schema) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (schema == null) {
            return result;
        }
        Object raw = schema.get("properties");
        if (!(raw instanceof Map<?, ?> map)) {
            return result;
        }
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() instanceof String key && entry.getValue() instanceof Map<?, ?> property) {
                result.put(key, (Map<String, Object>) property);
            }
        }
        return result;
    }

    private List<?> required(Map<String, Object> schema) {
        if (schema != null && schema.get("required") instanceof List<?> list) {
            return list;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> itemProperties(Map<String, Object> property) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        if (!(property.get("items") instanceof Map<?, ?> items)
                || !(items.get("properties") instanceof Map<?, ?> raw)) {
            return result;
        }
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() instanceof String field && entry.getValue() instanceof Map<?, ?> fieldProperty) {
                result.put(field, (Map<String, Object>) fieldProperty);
            }
        }
        return result;
    }

    private List<?> itemRequired(Map<String, Object> property) {
        if (property.get("items") instanceof Map<?, ?> items && items.get("required") instanceof List<?> list) {
            return list;
        }
        return List.of();
    }

    private String itemKeyOf(Map<String, Object> property) {
        return property.get("itemKey") instanceof String key ? key : null;
    }

    private int maxItems(Map<String, Object> property) {
        if (property.get("maxItems") instanceof Number number) {
            return Math.max(1, Math.min(MAX_ARRAY_ITEMS, number.intValue()));
        }
        return MAX_ARRAY_ITEMS;
    }

    private static String newRowId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String propertyType(Map<String, Object> property) {
        Object type = property.get("type");
        return type == null ? "string" : String.valueOf(type);
    }

    private boolean isSecret(Map<String, Object> property) {
        return Boolean.TRUE.equals(property.get("secret"));
    }

    private boolean hasValue(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof List<?> list) {
            return !list.isEmpty();
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        return !(value instanceof String text) || !text.isBlank();
    }

    private void checkType(String name, String type, Object value) {
        boolean valid = switch (type) {
            case "string" -> value instanceof String;
            case "integer" -> value instanceof Number number
                    && number.doubleValue() == Math.rint(number.doubleValue());
            case "number" -> value instanceof Number;
            case "boolean" -> value instanceof Boolean;
            default -> false;
        };
        if (!valid) {
            throw new IllegalArgumentException("配置项 " + name + " 的默认值类型与 " + type + " 不匹配");
        }
    }

    private Object coerce(String key, Map<String, Object> property, Object raw) {
        String type = propertyType(property);
        try {
            return switch (type) {
                case "string" -> {
                    String text = String.valueOf(raw).trim();
                    if (property.get("enum") instanceof List<?> enumValues && !enumValues.contains(text)) {
                        throw new IllegalArgumentException("配置项 " + key + " 的值必须是: " + enumValues);
                    }
                    yield text;
                }
                case "integer" -> {
                    long value;
                    if (raw instanceof Number number) {
                        value = number.longValue();
                    } else {
                        value = Long.parseLong(String.valueOf(raw).trim());
                    }
                    checkRange(key, property, value);
                    yield value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? (int) value : value;
                }
                case "number" -> {
                    double value = raw instanceof Number number
                            ? number.doubleValue() : Double.parseDouble(String.valueOf(raw).trim());
                    checkRange(key, property, value);
                    yield value;
                }
                case "boolean" -> {
                    if (raw instanceof Boolean bool) {
                        yield bool;
                    }
                    String text = String.valueOf(raw).trim();
                    if (!"true".equalsIgnoreCase(text) && !"false".equalsIgnoreCase(text)) {
                        throw new IllegalArgumentException("配置项 " + key + " 必须是布尔值");
                    }
                    yield Boolean.parseBoolean(text);
                }
                default -> throw new IllegalArgumentException("配置项 " + key + " 的类型不支持: " + type);
            };
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("配置项 " + key + " 的值格式不正确: " + raw);
        }
    }

    private void checkRange(String key, Map<String, Object> property, double value) {
        if (property.get("minimum") instanceof Number minimum && value < minimum.doubleValue()) {
            throw new IllegalArgumentException("配置项 " + key + " 不能小于 " + minimum);
        }
        if (property.get("maximum") instanceof Number maximum && value > maximum.doubleValue()) {
            throw new IllegalArgumentException("配置项 " + key + " 不能大于 " + maximum);
        }
    }
}
