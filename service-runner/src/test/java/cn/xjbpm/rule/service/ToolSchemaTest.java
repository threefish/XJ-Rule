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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 结构型参数必须把内部结构写进 JSON Schema。
 * <p>
 * 裸的 {"type":"object"} 会让模型把子字段平铺到上一层，裸的 {"type":"array"} 会让模型塞进字符串或对象。
 */
class ToolSchemaTest {

    /**
     * 自由字典参数：键与值都由调用方按场景决定，无法预先描述结构。
     * arguments 是目标工具自己的入参，schema 里无从得知。
     */
    private static final Set<String> FREE_FORM = Set.of(
            "execute_ruleflow.variables", "execute_qlexpress.variables");

    @Test
    void structuredParametersDeclareInnerSchema() {
        List<String> problems = new ArrayList<>();
        for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions()) {
            def.properties().forEach((name, schema) -> inspect(def.name() + "." + name, schema, problems));
        }
        assertThat(problems).isEmpty();
    }

    private static void inspect(String path, Object raw, List<String> problems) {
        if (!(raw instanceof Map<?, ?> schema)) {
            return;
        }
        Object type = schema.get("type");
        if ("array".equals(type)) {
            Object items = schema.get("items");
            if (!(items instanceof Map<?, ?>)) {
                problems.add(path + " 缺少 items");
                return;
            }
            inspect(path + "[]", items, problems);
            return;
        }
        if (!"object".equals(type)) {
            return;
        }
        Object properties = schema.get("properties");
        boolean described = properties instanceof Map<?, ?> || schema.get("additionalProperties") != null;
        if (!FREE_FORM.contains(path) && !described) {
            problems.add(path + " 缺少 properties");
            return;
        }
        if (properties instanceof Map<?, ?> map) {
            map.forEach((key, value) -> inspect(path + "." + key, value, problems));
        }
    }
}
