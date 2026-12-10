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

package cn.xjbpm.rule.service.tool;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ProbeConditionTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ProbeConditionTest {

    private static ProbeCondition.Condition condition(String path, String op, Object value) {
        Map<String, Object> raw = new java.util.LinkedHashMap<>();
        raw.put("path", path);
        raw.put("op", op);
        raw.put("value", value);
        return ProbeCondition.parse(raw);
    }

    @Test
    void matchesNestedBooleanField() {
        String result = "{\"number\":1654,\"building\":false,\"result\":\"SUCCESS\"}";

        assertThat(ProbeCondition.matches(condition("$.building", "eq", false), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.building", "eq", true), result)).isFalse();
        assertThat(ProbeCondition.matches(condition("$.result", "eq", "SUCCESS"), result)).isTrue();
    }

    @Test
    void matchesArrayIndexAndInOperator() {
        String result = "{\"jobs\":[{\"color\":\"blue\"},{\"color\":\"red\"}]}";

        assertThat(ProbeCondition.matches(condition("$.jobs[1].color", "eq", "red"), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.jobs[0].color", "in", List.of("blue", "green")), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.jobs[0].color", "notIn", List.of("blue")), result)).isFalse();
    }

    @Test
    void supportsContainsRegexAndNumericComparison() {
        String result = "{\"message\":\"BUILD SUCCESS\",\"progress\":0.75}";

        assertThat(ProbeCondition.matches(condition("$.message", "contains", "SUCCESS"), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.message", "regex", "^BUILD"), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.progress", "gte", 0.7), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.progress", "lt", 0.5), result)).isFalse();
    }

    @Test
    void handlesMissingFieldsAndExistsOperators() {
        String result = "{\"a\":1}";

        assertThat(ProbeCondition.matches(condition("$.missing", "eq", null), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.missing", "exists", null), result)).isFalse();
        assertThat(ProbeCondition.matches(condition("$.a", "exists", null), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$.missing", "notExists", null), result)).isTrue();
    }

    @Test
    void fallsBackToPlainTextForNonJsonResults() {
        String result = "Build finished successfully in 92s";

        assertThat(ProbeCondition.matches(condition("$", "contains", "successfully"), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$", "regex", "\\d+s$"), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$", "eq", result), result)).isTrue();
        assertThat(ProbeCondition.matches(condition("$", "gt", "1"), result)).isFalse();
    }

    @Test
    void rejectsUnsafePathAndUnknownOperator() {
        assertThatThrownBy(() -> ProbeCondition.parse(Map.of("path", "a.b", "op", "eq", "value", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProbeCondition.parse(Map.of("path", "$..a", "op", "eq", "value", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProbeCondition.parse(Map.of("path", "$[*]", "op", "eq", "value", 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ProbeCondition.parse(Map.of("path", "$.a", "op", "script", "value", 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
