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

package cn.xjbpm.rule.mcp.tool;

import com.alibaba.qlexpress4.exception.QLTimeoutException;
import io.modelcontextprotocol.spec.McpSchema;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QLExpressionToolHandlerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class QLExpressionToolHandlerTest {

    private final QLExpressionToolHandler handler = new QLExpressionToolHandler();

    @Test
    void decimalArithmeticIsExact() {
        JSONObject response = executeOk("0.1 + 0.2", null);

        assertTrue(response.getBoolean("success"));
        assertEquals("0.3", response.getString("result"));
        assertEquals("decimal", response.getString("resultType"));
        assertEquals(1, response.getInt("scale"));
        assertTrue(response.has("elapsedMillis"));
    }

    @Test
    void calculatesAmountWithVariablesAndRound() {
        JSONObject response = executeOk("round(principal * rate, 2)",
                Map.of("principal", 10000.50d, "rate", 0.045d));

        assertEquals("450.02", response.getString("result"));
        assertEquals("decimal", response.getString("resultType"));
        assertEquals(2, response.getInt("scale"));
    }

    @Test
    void roundUsesHalfUpAndDefaultsToTwoDecimals() {
        assertEquals("33.33", executeOk("round(100 / 3, 2)", null).getString("result"));
        assertEquals("2.35", executeOk("round(2.345)", null).getString("result"));
        assertEquals("3.33", executeOk("a = 10; b = 3; round(a / b, 2)", null).getString("result"));
    }

    @Test
    void sumAddsDecimalsExactly() {
        assertEquals("6.6", executeOk("sum(1.1, 2.2, 3.3)", null).getString("result"));
        assertEquals("30.3", executeOk("sum(items)", Map.of("items", List.of(10.10d, 20.20d)))
                .getString("result"));
    }

    @Test
    void blocksJavaClassAndMemberAccess() {
        assertTrue(executeError("Runtime.getRuntime()", null).contains("沙箱"));
        assertTrue(executeError("new java.io.File(\".\")", null).contains("沙箱"));
        assertTrue(executeError("BigDecimal.ONE", null).contains("沙箱"));
    }

    @Test
    void rejectsScriptsThatCanSwallowTimeout() {
        String text = executeError("try { 1 } catch (e) { 2 }", null);

        assertTrue(text.contains("不支持"), text);
        assertTrue(text.contains("try"), text);
    }

    @Test
    void rejectsHugeExponentLiterals() {
        assertTrue(executeError("1e999999999 + 1", null).contains("指数"));
    }

    @Test
    void rejectsTooLongScript() {
        String script = "1 + ".repeat(1000) + "1";

        assertTrue(script.length() > 4000);
        assertTrue(executeError(script, null).contains("4000"));
    }

    @Test
    void interruptsInfiniteLoops() {
        assertThrows(QLTimeoutException.class,
                () -> QLExpressionToolHandler.executeScript("while (true) {\n 1\n}", Map.of(), 100L));
    }

    @Test
    void rejectsNonFiniteAndUnsupportedVariables() {
        assertTrue(executeError("1 + 1", Map.of("bad", Double.NaN)).contains("NaN"));
        assertTrue(executeError("1 + 1", Map.of("bad", new Object())).contains("不支持的类型"));
    }

    @Test
    void rejectsDeeplyNestedVariables() {
        Map<String, Object> nested = Map.of("v", 1);
        for (int i = 0; i < 6; i++) {
            nested = Map.of("v", nested);
        }

        assertTrue(executeError("1 + 1", nested).contains("嵌套层数"));
    }

    @Test
    void formatsCollectionResults() {
        JSONObject response = executeOk("[1, 2, 3]", null);

        assertEquals("list", response.getString("resultType"));
        JSONArray array = new JSONArray(response.getString("result"));
        assertEquals(3, array.length());
        assertEquals(2, array.getInt(1));
    }

    @Test
    void formatsBooleanAndStringResults() {
        assertEquals("boolean", executeOk("true && false", null).getString("resultType"));
        assertEquals("abc1", executeOk("\"abc\" + 1", null).getString("result"));
    }

    private JSONObject executeOk(String script, Map<String, Object> variables) {
        McpSchema.CallToolResult result = handler.executeQlExpression(null, args(script, variables));
        String text = text(result);
        assertFalse(Boolean.TRUE.equals(result.isError()), text);
        return new JSONObject(text);
    }

    private String executeError(String script, Map<String, Object> variables) {
        McpSchema.CallToolResult result = handler.executeQlExpression(null, args(script, variables));
        String text = text(result);
        assertTrue(Boolean.TRUE.equals(result.isError()), text);
        return text;
    }

    private static Map<String, Object> args(String script, Map<String, Object> variables) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("script", script);
        if (variables != null) {
            args.put("variables", variables);
        }
        return args;
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }
}
