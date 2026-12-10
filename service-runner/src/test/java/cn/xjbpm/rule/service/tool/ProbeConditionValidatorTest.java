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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ProbeConditionValidatorTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ProbeConditionValidatorTest {

    /** 队列项进入构建后插件摊平出的结构：没有 executable，只有顶层 buildNumber */
    private static final String QUEUE_RESULT = "{\"jobFullName\":\"canjiajiu-service\","
            + "\"state\":\"STARTED\",\"buildNumber\":1672,\"url\":\"http://jenkins/job/x/1672/\"}";

    private static ProbeCondition.Condition condition(String path, String op, Object value) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("path", path);
        raw.put("op", op);
        raw.put("value", value);
        return ProbeCondition.parse(raw);
    }

    @Test
    void flagsWrongPathAndOffersRealOnes() {
        ProbeConditionValidator.Result result = ProbeConditionValidator
                .validate(condition("$.executable.number", "exists", null), null, QUEUE_RESULT);

        assertThat(result.valid()).isFalse();
        assertThat(result.missingPath()).isEqualTo("$.executable.number");
        assertThat(result.candidates()).contains("$.buildNumber=1672");
        assertThat(result.modelHint()).contains("$.executable.number 在本次探测结果中不存在")
                .contains("$.buildNumber=1672");
    }

    @Test
    void doesNotInterruptWhenFieldMightSimplyBeMissing() {
        // 构建进行中：result 还没出现，且结果里没有名字相近的字段，不能判定条件写错
        String building = "{\"number\":1672,\"building\":true,\"duration\":0}";

        assertThat(ProbeConditionValidator.validate(condition("$.result", "eq", "SUCCESS"),
                null, building).valid()).isTrue();
    }

    @Test
    void passesThroughPlainTextAndRootPaths() {
        assertThat(ProbeConditionValidator.validate(condition("$.status", "eq", "OK"), null,
                "构建中，请稍候").valid()).isTrue();
        assertThat(ProbeConditionValidator.validate(condition("$", "contains", "STARTED"), null,
                QUEUE_RESULT).valid()).isTrue();
    }

    @Test
    void skipsNotExistsConditions() {
        assertThat(ProbeConditionValidator.validate(condition("$.executable.number", "notExists", null),
                null, QUEUE_RESULT).valid()).isTrue();
    }

    @Test
    void checksFailIfWhenUntilMatches() {
        ProbeConditionValidator.Result result = ProbeConditionValidator.validate(
                condition("$.state", "eq", "STARTED"), condition("$.fail.result", "eq", "FAILURE"), QUEUE_RESULT);

        assertThat(result.valid()).isTrue();
    }

    @Test
    void listsPathsIncludingArrayItems() {
        List<String> paths = ProbeConditionValidator.resultPaths("{\"a\":1,\"jobs\":[{\"color\":\"blue\"}]}");

        assertThat(paths).containsExactly("$.a=1", "$.jobs=[1]", "$.jobs[0]={…}", "$.jobs[0].color=\"blue\"");
    }

    @Test
    void emptyPathsForPlainText() {
        assertThat(ProbeConditionValidator.resultPaths("构建中")).isEmpty();
    }
}
