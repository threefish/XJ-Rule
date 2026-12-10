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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import com.alibaba.qlexpress4.Express4Runner;
import com.alibaba.qlexpress4.InitOptions;
import com.alibaba.qlexpress4.QLOptions;
import com.alibaba.qlexpress4.exception.QLException;
import com.alibaba.qlexpress4.exception.QLTimeoutException;
import com.alibaba.qlexpress4.runtime.Parameters;
import com.alibaba.qlexpress4.security.QLSecurityStrategy;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QLExpress 脚本执行工具处理器
 * <p>
 * 为 LLM 提供安全的十进制精确计算能力，主要用于金额、税费、利息等场景。
 * 独立于 {@code QLExpressUtils}，使用隔离沙箱 + 纯函数白名单 + 资源限制，
 * 脚本无法访问任何 Java 类、方法或系统命令。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class QLExpressionToolHandler {

    private static final int MAX_SCRIPT_LENGTH = 4000;
    private static final long EXECUTION_TIMEOUT_MILLIS = 2000;
    private static final int MAX_VARIABLE_DEPTH = 5;
    private static final int MAX_COLLECTION_SIZE = 200;
    private static final int MAX_VARIABLE_NODES = 2000;
    private static final int MAX_RESULT_CHARS = 20000;
    private static final int MAX_NUMBER_PRECISION = 1000;
    private static final int MAX_ROUND_SCALE = 10;
    private static final long MAX_EXPONENT = 1000;

    private static final Pattern FORBIDDEN_KEYWORDS = Pattern.compile("\\b(try|catch|finally|throw)\\b");
    private static final Pattern EXPONENT_LITERAL =
            Pattern.compile("(?i)(?<![\\w.])\\d+(?:\\.\\d+)?[eE]([+-]?\\d+)");

    private static final Express4Runner RUNNER = createRunner();

    private static Express4Runner createRunner() {
        Express4Runner runner = new Express4Runner(InitOptions.builder()
                .classSupplier(cls -> null)
                .securityStrategy(QLSecurityStrategy.isolation())
                .allowPrivateAccess(false)
                .build());
        if (!runner.addFunction("round", (qContext, parameters) -> round(parameters))) {
            throw new IllegalStateException("注册 QLExpress 函数 round 失败");
        }
        if (!runner.addVarArgsFunction("sum", args -> sum(args))) {
            throw new IllegalStateException("注册 QLExpress 函数 sum 失败");
        }
        return runner;
    }

    public McpSchema.CallToolResult executeQlExpression(McpSyncServerExchange exchange, Map<String, Object> args) {
        Map<String, Object> safeArgs = args != null ? args : Map.of();
        String script = McpResponseConverter.getStringParam(safeArgs, "script");
        long start = System.currentTimeMillis();
        try {
            validateScript(script);
            Map<String, Object> variables = sanitizeVariables(safeArgs.get("variables"));
            Object value = executeScript(script.trim(), variables, EXECUTION_TIMEOUT_MILLIS);
            Map<String, Object> response = buildSuccessResult(value, System.currentTimeMillis() - start);
            log.info("execute_qlexpress 完成: scriptLength={}, variableCount={}, resultType={}, elapsed={}ms",
                    script.trim().length(), variables.size(), response.get("resultType"),
                    response.get("elapsedMillis"));
            return McpResponseConverter.success(response);
        } catch (QLTimeoutException e) {
            log.warn("execute_qlexpress 超时: scriptLength={}", script != null ? script.length() : 0);
            return McpResponseConverter.error("脚本执行超时（超过 " + EXECUTION_TIMEOUT_MILLIS
                    + " ms），请简化计算或拆分为多步");
        } catch (QLException e) {
            log.info("execute_qlexpress 脚本错误: scriptLength={}, message={}",
                    script != null ? script.length() : 0, e.getMessage());
            return McpResponseConverter.error(describeQlException(e));
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            log.error("execute_qlexpress 执行异常", e);
            return McpResponseConverter.error("脚本执行失败: " + e.getMessage());
        }
    }

    static Object executeScript(String script, Map<String, Object> variables, long timeoutMillis) {
        QLOptions options = QLOptions.builder()
                .precise(true)
                .timeoutMillis(timeoutMillis)
                .cache(false)
                .polluteUserContext(false)
                .maxArrLength(MAX_COLLECTION_SIZE)
                .build();
        return RUNNER.execute(script, variables, options).getResult();
    }

    static void validateScript(String script) {
        if (script == null || script.isBlank()) {
            throw new IllegalArgumentException("script 不能为空");
        }
        String trimmed = script.trim();
        if (trimmed.length() > MAX_SCRIPT_LENGTH) {
            throw new IllegalArgumentException("script 长度不能超过 " + MAX_SCRIPT_LENGTH + " 字符");
        }
        Matcher forbidden = FORBIDDEN_KEYWORDS.matcher(trimmed);
        if (forbidden.find()) {
            throw new IllegalArgumentException("出于安全考虑，脚本不支持 " + forbidden.group(1)
                    + "（异常捕获会吞掉执行超时异常）");
        }
        Matcher exponent = EXPONENT_LITERAL.matcher(trimmed);
        while (exponent.find()) {
            long value;
            try {
                value = Long.parseLong(exponent.group(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("数字指数格式非法: " + exponent.group());
            }
            if (Math.abs(value) > MAX_EXPONENT) {
                throw new IllegalArgumentException("数字指数不能超过 " + MAX_EXPONENT + "，请拆分计算");
            }
        }
    }

    static Map<String, Object> sanitizeVariables(Object raw) {
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("variables 必须是 JSON 对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        int[] budget = {MAX_VARIABLE_NODES};
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("variables 的键必须是字符串");
            }
            if (key.length() > 64) {
                throw new IllegalArgumentException("variables 的变量名过长: " + key);
            }
            result.put(key, sanitizeValue(entry.getValue(), 1, budget));
        }
        return result;
    }

    private static Object sanitizeValue(Object value, int depth, int[] budget) {
        if (--budget[0] < 0) {
            throw new IllegalArgumentException("variables 结构过于复杂，最多 " + MAX_VARIABLE_NODES + " 个节点");
        }
        if (value == null || value instanceof Boolean) {
            return value;
        }
        if (value instanceof String text) {
            if (text.length() > MAX_SCRIPT_LENGTH) {
                throw new IllegalArgumentException("variables 中的字符串长度不能超过 " + MAX_SCRIPT_LENGTH + " 字符");
            }
            return text;
        }
        if (value instanceof Number number) {
            BigDecimal decimal = toBigDecimal(number, "variables 中的数字");
            ensureNumberRange(decimal);
            return decimal;
        }
        if (depth >= MAX_VARIABLE_DEPTH) {
            throw new IllegalArgumentException("variables 嵌套层数不能超过 " + MAX_VARIABLE_DEPTH);
        }
        if (value instanceof Collection<?> collection) {
            if (collection.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("variables 中的数组长度不能超过 " + MAX_COLLECTION_SIZE);
            }
            List<Object> list = new ArrayList<>(collection.size());
            for (Object item : collection) {
                list.add(sanitizeValue(item, depth + 1, budget));
            }
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("variables 中的对象字段数不能超过 " + MAX_COLLECTION_SIZE);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || key.length() > 64) {
                    throw new IllegalArgumentException("variables 嵌套对象的键必须是不超过 64 字符的字符串");
                }
                result.put(key, sanitizeValue(entry.getValue(), depth + 1, budget));
            }
            return result;
        }
        throw new IllegalArgumentException("variables 不支持的类型: " + value.getClass().getSimpleName()
                + "，仅支持数字、字符串、布尔、null、数组和对象");
    }

    static Map<String, Object> buildSuccessResult(Object value, long elapsedMillis) {
        FormattedResult formatted = formatResult(value);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("result", formatted.text());
        response.put("resultType", formatted.type());
        if (formatted.scale() != null) {
            response.put("scale", formatted.scale());
        }
        response.put("elapsedMillis", elapsedMillis);
        return response;
    }

    static FormattedResult formatResult(Object value) {
        if (value == null) {
            return new FormattedResult(null, "null", null);
        }
        if (value instanceof BigDecimal decimal) {
            ensureNumberRange(decimal);
            return new FormattedResult(decimal.toPlainString(), "decimal", decimal.scale());
        }
        if (value instanceof BigInteger integer) {
            if (integer.abs().toString().length() > MAX_RESULT_CHARS) {
                throw new IllegalArgumentException("计算结果过大，请拆分计算");
            }
            return new FormattedResult(integer.toString(), "integer", null);
        }
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            return new FormattedResult(value.toString(), "integer", null);
        }
        if (value instanceof Float || value instanceof Double) {
            throw new IllegalArgumentException("计算结果包含非精确浮点数，请使用 round 或将数字作为 variables 传入");
        }
        if (value instanceof Boolean || value instanceof String) {
            String text = value.toString();
            if (text.length() > MAX_RESULT_CHARS) {
                throw new IllegalArgumentException("计算结果过长，最多返回 " + MAX_RESULT_CHARS + " 字符");
            }
            return new FormattedResult(text, value instanceof Boolean ? "boolean" : "string", null);
        }
        if (value instanceof Collection<?> || value instanceof Map<?, ?>) {
            int[] budget = {MAX_VARIABLE_NODES};
            Object normalized = normalizeJsonValue(value, 1, budget);
            String json = JsonUtils.obj2Json(normalized);
            if (json.length() > MAX_RESULT_CHARS) {
                throw new IllegalArgumentException("计算结果过大，最多返回 " + MAX_RESULT_CHARS + " 字符");
            }
            return new FormattedResult(json,
                    value instanceof Collection<?> ? "list" : "map", null);
        }
        throw new IllegalArgumentException("计算结果类型不支持: " + value.getClass().getSimpleName());
    }

    private static Object normalizeJsonValue(Object value, int depth, int[] budget) {
        if (--budget[0] < 0) {
            throw new IllegalArgumentException("计算结果结构过于复杂");
        }
        if (value == null || value instanceof Boolean || value instanceof String) {
            return value;
        }
        if (value instanceof BigDecimal decimal) {
            ensureNumberRange(decimal);
            return decimal.toPlainString();
        }
        if (value instanceof BigInteger integer) {
            return integer.toString();
        }
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            return value;
        }
        if (depth >= MAX_VARIABLE_DEPTH) {
            throw new IllegalArgumentException("计算结果嵌套层数超过 " + MAX_VARIABLE_DEPTH);
        }
        if (value instanceof Collection<?> collection) {
            if (collection.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("计算结果数组长度超过 " + MAX_COLLECTION_SIZE);
            }
            List<Object> list = new ArrayList<>(collection.size());
            for (Object item : collection) {
                list.add(normalizeJsonValue(item, depth + 1, budget));
            }
            return list;
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > MAX_COLLECTION_SIZE) {
                throw new IllegalArgumentException("计算结果对象字段数超过 " + MAX_COLLECTION_SIZE);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), normalizeJsonValue(entry.getValue(), depth + 1, budget));
            }
            return result;
        }
        throw new IllegalArgumentException("计算结果包含不支持的类型: " + value.getClass().getSimpleName());
    }

    private static BigDecimal round(Parameters parameters) {
        if (parameters.size() < 1 || parameters.size() > 2) {
            throw new IllegalArgumentException("round(value[, scale]) 参数数量应为 1 或 2");
        }
        BigDecimal value = requireNumber(parameters.getValue(0), "round 的第一个参数");
        int scale = parameters.size() == 2 ? requireScale(parameters.getValue(1)) : 2;
        return value.setScale(scale, RoundingMode.HALF_UP);
    }

    private static BigDecimal sum(Object[] args) {
        if (args == null || args.length == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        int count = 0;
        for (Object arg : args) {
            if (arg instanceof Collection<?> collection) {
                for (Object item : collection) {
                    total = total.add(requireNumber(item, "sum 的列表元素"));
                    count++;
                    if (count > MAX_COLLECTION_SIZE) {
                        throw new IllegalArgumentException("sum 的参数数量不能超过 " + MAX_COLLECTION_SIZE);
                    }
                }
            } else {
                total = total.add(requireNumber(arg, "sum 的参数"));
                count++;
                if (count > MAX_COLLECTION_SIZE) {
                    throw new IllegalArgumentException("sum 的参数数量不能超过 " + MAX_COLLECTION_SIZE);
                }
            }
        }
        return total;
    }

    private static int requireScale(Object value) {
        BigDecimal decimal = requireNumber(value, "round 的 scale");
        try {
            int scale = decimal.stripTrailingZeros().intValueExact();
            if (scale < 0 || scale > MAX_ROUND_SCALE) {
                throw new IllegalArgumentException("round 的 scale 必须在 0-" + MAX_ROUND_SCALE + " 之间");
            }
            return scale;
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("round 的 scale 必须是整数");
        }
    }

    private static BigDecimal requireNumber(Object value, String label) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(label + "必须是数字");
        }
        BigDecimal decimal = toBigDecimal((Number) value, label);
        ensureNumberRange(decimal);
        return decimal;
    }

    private static BigDecimal toBigDecimal(Number number, String label) {
        if (number instanceof BigDecimal decimal) {
            return decimal;
        }
        if (number instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (number instanceof Double d && !Double.isFinite(d)) {
            throw new IllegalArgumentException(label + "不能是 NaN 或 Infinity");
        }
        if (number instanceof Float f && !Float.isFinite(f)) {
            throw new IllegalArgumentException(label + "不能是 NaN 或 Infinity");
        }
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "不是有效的数字: " + number);
        }
    }

    private static void ensureNumberRange(BigDecimal value) {
        long adjustedExponent = (long) value.precision() - value.scale();
        if (value.precision() > MAX_NUMBER_PRECISION
                || Math.abs((long) value.scale()) > MAX_NUMBER_PRECISION
                || Math.abs(adjustedExponent) > MAX_NUMBER_PRECISION) {
            throw new IllegalArgumentException("数字精度或数量级超出限制，请拆分计算");
        }
    }

    private static String describeQlException(QLException e) {
        String message = e.getMessage() == null ? "" : e.getMessage();
        if (message.contains("METHOD_NOT_FOUND") || message.contains("FIELD_NOT_FOUND")
                || message.contains("NULL_METHOD_ACCESS") || message.contains("NULL_FIELD_ACCESS")
                || message.contains("NULL_CONSTRUCTOR_ACCESS") || message.contains("CONSTRUCTOR")
                || message.contains("CLASS_NOT_FOUND")) {
            return "脚本禁止访问 Java 类、方法或构造器（沙箱隔离），仅支持纯表达式计算和 round/sum 函数";
        }
        String singleLine = message.replaceAll("\\s+", " ").trim();
        return "QLExpress 执行失败: " + McpResponseConverter.truncate(singleLine, 600);
    }

    record FormattedResult(String text, String type, Integer scale) {
    }
}
