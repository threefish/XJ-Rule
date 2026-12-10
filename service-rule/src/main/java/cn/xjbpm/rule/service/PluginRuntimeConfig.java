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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 插件执行时使用的配置快照。
 *
 * @param values          已合并默认值的配置
 * @param missingRequired 缺失的必填项
 * @param secretValues    secret 配置值，用于结果与日志脱敏
 */
public record PluginRuntimeConfig(Map<String, Object> values,
                                  List<String> missingRequired,
                                  List<String> secretValues) {

    public static PluginRuntimeConfig empty() {
        return new PluginRuntimeConfig(Map.of(), List.of(), List.of());
    }

    public boolean ready() {
        return missingRequired.isEmpty();
    }

    public Map<String, Object> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public String redact(String text) {
        if (text == null || text.isEmpty() || secretValues.isEmpty()) {
            return text;
        }
        String result = text;
        for (String secret : secretValues) {
            result = result.replace(secret, "***");
        }
        return result;
    }

    public Object redactDeep(Object value) {
        if (secretValues.isEmpty() || value == null) {
            return value;
        }
        if (value instanceof String text) {
            return redact(text);
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object key = entry.getKey() instanceof String text ? redact(text) : entry.getKey();
                copy.put(key, redactDeep(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(redactDeep(item));
            }
            return copy;
        }
        return value;
    }
}
