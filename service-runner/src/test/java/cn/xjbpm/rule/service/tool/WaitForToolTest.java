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

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * WaitForToolTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class WaitForToolTest {

    private static Map<String, Object> condition(String path, String op, Object value) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("path", path);
        map.put("op", op);
        map.put("value", value);
        return map;
    }

    private static Map<String, Object> args(String tool, Map<String, Object> probeArgs) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("tool", tool);
        raw.put("arguments", probeArgs);
        raw.put("until", condition("$.building", "eq", false));
        return raw;
    }

    @Test
    void appliesDefaultsAndServerCap() {
        WaitForTool tool = WaitForTool.parse(args("plugin_jenkins_query", Map.of("action", "build_detail")), 120);

        assertThat(tool.probeTool()).isEqualTo("plugin_jenkins_query");
        assertThat(tool.intervalSeconds()).isEqualTo(WaitForTool.DEFAULT_INTERVAL_SECONDS);
        assertThat(tool.maxWaitSeconds()).isEqualTo(120);
        assertThat(tool.expectedSeconds()).isNull();
        assertThat(tool.reason()).isEqualTo("等待任务完成");
        assertThat(tool.failIf()).isNull();
    }

    @Test
    void parsesExpectedSecondsAndClampsBounds() {
        Map<String, Object> raw = args("query_db", Map.of("sql", "select 1"));
        raw.put("expectedSeconds", 90);
        assertThat(WaitForTool.parse(raw, 120).expectedSeconds()).isEqualTo(90);

        Map<String, Object> tiny = args("query_db", Map.of("sql", "select 1"));
        tiny.put("expectedSeconds", 1);
        assertThat(WaitForTool.parse(tiny, 120).expectedSeconds()).isEqualTo(WaitForTool.MIN_EXPECTED_SECONDS);

        Map<String, Object> huge = args("query_db", Map.of("sql", "select 1"));
        huge.put("expectedSeconds", 999_999);
        assertThat(WaitForTool.parse(huge, 120).expectedSeconds()).isEqualTo(WaitForTool.MAX_EXPECTED_SECONDS);
    }

    @Test
    void clampsIntervalAndWaitBounds() {
        Map<String, Object> raw = args("query_db", Map.of("sql", "select 1"));
        raw.put("intervalSeconds", 1);
        raw.put("maxWaitSeconds", 9999);
        WaitForTool tooSmall = WaitForTool.parse(raw, 120);

        Map<String, Object> raw2 = args("query_db", Map.of("sql", "select 1"));
        raw2.put("intervalSeconds", 999);
        raw2.put("maxWaitSeconds", 1);
        WaitForTool tooLarge = WaitForTool.parse(raw2, 120);

        assertThat(tooSmall.intervalSeconds()).isEqualTo(WaitForTool.MIN_INTERVAL_SECONDS);
        assertThat(tooSmall.maxWaitSeconds()).isEqualTo(120);
        // 模型请求值原样保留，挂起信息才能说明被谁夹取
        assertThat(tooSmall.requestedMaxWaitSeconds()).isEqualTo(9999);
        assertThat(tooLarge.intervalSeconds()).isEqualTo(WaitForTool.MAX_INTERVAL_SECONDS);
        assertThat(tooLarge.maxWaitSeconds()).isEqualTo(WaitForTool.MIN_MAX_WAIT_SECONDS);
        assertThat(tooLarge.requestedMaxWaitSeconds()).isEqualTo(1);
    }

    @Test
    void fingerprintIsStableAcrossKeyOrder() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("action", "build_detail");
        first.put("filter", Map.of("job", "app", "buildNumber", 1654));

        Map<String, Object> second = new LinkedHashMap<>();
        second.put("filter", Map.of("buildNumber", 1654, "job", "app"));
        second.put("action", "build_detail");

        WaitForTool a = WaitForTool.parse(args("plugin_jenkins_query", first), 120);
        WaitForTool b = WaitForTool.parse(args("plugin_jenkins_query", second), 120);

        assertThat(a.argsHash()).isEqualTo(b.argsHash());
        assertThat(a.approvedFor("plugin_jenkins_query", second)).isTrue();
    }

    @Test
    void fingerprintChangesWhenProbeOrArgumentsChange() {
        WaitForTool original = WaitForTool.parse(args("query_db", Map.of("sql", "select 1")), 120);

        assertThat(original.approvedFor("query_db", Map.of("sql", "select 2"))).isFalse();
        assertThat(original.approvedFor("execute_db_ddl", Map.of("sql", "select 1"))).isFalse();
    }

    @Test
    void flattenedArgumentsGetActionableError() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("action", "build_detail");
        raw.put("buildNumber", 1657);
        raw.put("until", condition("$.result", "exists", null));

        assertThatThrownBy(() -> WaitForTool.parse(raw, 120))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tool")
                .hasMessageContaining("arguments")
                .hasMessageContaining("plugin_jenkins_query");
    }

    @Test
    void acceptsLegacyProbeWrapper() {
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("tool", "plugin_jenkins_query");
        probe.put("arguments", Map.of("action", "build_detail", "buildNumber", 1657));
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("probe", probe);
        raw.put("until", condition("$.result", "exists", null));

        WaitForTool parsed = WaitForTool.parse(raw, 120);
        WaitForTool expected = WaitForTool.parse(
                args("plugin_jenkins_query", Map.of("action", "build_detail", "buildNumber", 1657)), 120);

        assertThat(parsed.probeTool()).isEqualTo("plugin_jenkins_query");
        assertThat(parsed.argsHash()).isEqualTo(expected.argsHash());
    }

    @Test
    void acceptsJsonStringArguments() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("tool", "plugin_jenkins_query");
        raw.put("arguments", "{\"action\":\"build_detail\",\"buildNumber\":1657}");
        raw.put("until", condition("$.result", "exists", null));

        WaitForTool parsed = WaitForTool.parse(raw, 120);
        WaitForTool expected = WaitForTool.parse(
                args("plugin_jenkins_query", Map.of("action", "build_detail", "buildNumber", 1657)), 120);

        assertThat(parsed.argsJson()).isEqualTo(expected.argsJson());
        assertThat(parsed.argsHash()).isEqualTo(expected.argsHash());
        assertThat(parsed.approvedFor("plugin_jenkins_query",
                Map.of("action", "build_detail", "buildNumber", 1657))).isTrue();
    }

    @Test
    void rejectsMissingToolOrUntil() {
        assertThatThrownBy(() -> WaitForTool.parse(Map.of(), 120))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, Object> noUntil = new LinkedHashMap<>();
        noUntil.put("tool", "query_db");
        assertThatThrownBy(() -> WaitForTool.parse(noUntil, 120))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
