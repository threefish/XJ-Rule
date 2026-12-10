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
package cn.xjbpm.rule.agentx.schedule;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.constant.TimeFormats;
import cn.xjbpm.rule.constant.ToolNames;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 重复调用工具：本轮内按固定间隔、固定次数串行调用同一个只读工具。
 * <p>
 * 次数与间隔由服务端保证，避免模型自行并行/分批调用导致次数错乱；
 * 目标必须是只读、无需人工执行的内置工具，否则重复执行会绕过审批或挂起轮次。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class AgentXRepeatTool extends AgentXTool {

    public static final String NAME = ToolNames.REPEAT_TOOL;

    private static final DateTimeFormatter TIME = TimeFormats.DATE_TIME_FORMATTER;
    private static final String TRUNCATED_SUFFIX = "…（结果过长，已截断）";

    private final AgentXToolContext toolContext;
    private final AgentXProperties properties;
    private final AgentXToolkitFactory toolkitFactory;
    private final ObjectMapper objectMapper;
    private final Ticker ticker;

    public AgentXRepeatTool(AgentXToolContext context, AgentXProperties properties,
                            AgentXToolkitFactory toolkitFactory, ObjectMapper objectMapper) {
        this(context, properties, toolkitFactory, objectMapper, new SystemTicker());
    }

    AgentXRepeatTool(AgentXToolContext context, AgentXProperties properties,
                     AgentXToolkitFactory toolkitFactory, ObjectMapper objectMapper, Ticker ticker) {
        super(spec(properties), context);
        this.toolContext = context;
        this.properties = properties;
        this.toolkitFactory = toolkitFactory;
        this.objectMapper = objectMapper;
        this.ticker = ticker;
    }

    private static Spec spec(AgentXProperties properties) {
        AgentXProperties.Repeat cfg = properties.getRepeat();
        int maxTimes = Math.max(1, cfg.getMaxTimes());
        int minInterval = Math.max(1, cfg.getMinIntervalSeconds());
        int maxInterval = Math.max(minInterval, cfg.getMaxIntervalSeconds());
        int defaultInterval = Math.max(minInterval, Math.min(maxInterval, cfg.getDefaultIntervalSeconds()));

        Map<String, Object> props = new LinkedHashMap<>();
        props.put("tool", Map.of("type", "string",
                "description", "要重复调用的只读工具名，如 query_db、plugin_xxx_search"));
        props.put("arguments", Map.of("type", "object",
                "description", "传给目标工具的参数对象，每轮原样使用；目标工具无参数时省略"));
        props.put("times", Map.of("type", "integer",
                "description", "执行次数，1-" + maxTimes));
        props.put("intervalSeconds", Map.of("type", "integer",
                "description", "两次调用开始时间之间的间隔秒数（" + minInterval + "-" + maxInterval
                        + "），默认 " + defaultInterval + "；最后一次执行后不再等待"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("tool", "times"));
        return new Spec(NAME,
                "按固定间隔、固定次数串行重复调用同一个只读工具，执行次数与间隔由服务端保证。"
                        + "用户要求「每 N 秒执行一次、共 M 次」时用本工具一次完成，"
                        + "不要自己并行或分批调用同一工具凑次数；"
                        + "本工具会等到全部执行完再返回，等待某个条件成立请用 wait_for。",
                schema, true, false);
    }

    @Override
    protected String execute(Map<String, Object> input) {
        AgentXProperties.Repeat cfg = properties.getRepeat();
        Map<String, Object> args = input == null ? Map.of() : input;
        String target = text(args.get("tool"));
        if (target.isEmpty()) {
            throw new IllegalArgumentException("tool 不能为空");
        }

        int times = intOf(args.get("times"), 0);
        int maxTimes = Math.max(1, cfg.getMaxTimes());
        if (times < 1 || times > maxTimes) {
            throw new IllegalArgumentException("times 必须在 1-" + maxTimes + " 之间，收到: " + times);
        }

        int minInterval = Math.max(1, cfg.getMinIntervalSeconds());
        int maxInterval = Math.max(minInterval, cfg.getMaxIntervalSeconds());
        int interval = args.get("intervalSeconds") == null
                ? Math.max(minInterval, Math.min(maxInterval, cfg.getDefaultIntervalSeconds()))
                : intOf(args.get("intervalSeconds"), -1);
        if (interval < minInterval || interval > maxInterval) {
            throw new IllegalArgumentException("intervalSeconds 必须在 " + minInterval
                    + "-" + maxInterval + " 秒之间，收到: " + interval);
        }

        long estimatedMs = (long) (times - 1) * interval * 1000L;
        long maxTotalMs = Math.max(1, cfg.getMaxTotalSeconds()) * 1000L;
        if (estimatedMs > maxTotalMs) {
            throw new IllegalArgumentException("预计总时长 " + (estimatedMs / 1000) + " 秒，超过上限 "
                    + (maxTotalMs / 1000) + " 秒；请减少次数或缩短间隔");
        }

        Toolkit toolkit = toolkitFactory.build(toolContext);
        ToolBase targetTool = resolveTarget(toolkit, target);
        Map<String, Object> targetArgs = mapOf(args.get("arguments"));
        int callTimeout = Math.max(1, cfg.getCallTimeoutSeconds());
        int resultMaxChars = cfg.getResultMaxChars() > 0 ? cfg.getResultMaxChars() : 1500;
        int maxErrors = Math.max(1, cfg.getMaxConsecutiveErrors());
        long intervalNanos = interval * 1_000_000_000L;

        log.info("repeat_tool 开始: sessionId={}, tool={}, times={}, interval={}s",
                toolContext.sessionId(), target, times, interval);
        LocalDateTime startedAt = LocalDateTime.now();
        long start = ticker.nanoTime();
        long nextStart = start;
        List<Map<String, Object>> rounds = new ArrayList<>();
        int succeeded = 0;
        int failed = 0;
        int consecutiveErrors = 0;
        boolean stopped = false;
        String stopReason = null;

        for (int index = 1; index <= times; index++) {
            long now = ticker.nanoTime();
            if (now < nextStart) {
                ticker.sleep(Math.max(0, (nextStart - now + 999_999L) / 1_000_000L));
            }
            long roundStart = ticker.nanoTime();
            if (index > 1 && roundStart - start >= maxTotalMs * 1_000_000L) {
                stopped = true;
                stopReason = "已达到总时长上限 " + (maxTotalMs / 1000) + " 秒，提前停止";
                break;
            }

            Round round = callOnce(targetTool, target, targetArgs, index, roundStart,
                    callTimeout, resultMaxChars);
            rounds.add(round.view());
            if (round.ok()) {
                succeeded++;
                consecutiveErrors = 0;
            } else {
                failed++;
                consecutiveErrors++;
                if (consecutiveErrors >= maxErrors) {
                    stopped = true;
                    stopReason = "连续失败 " + consecutiveErrors + " 次，提前停止";
                    break;
                }
            }
            nextStart = roundStart + intervalNanos;
        }

        LocalDateTime finishedAt = LocalDateTime.now();
        long elapsedMs = Math.max(0, (ticker.nanoTime() - start) / 1_000_000L);
        log.info("repeat_tool 结束: sessionId={}, tool={}, executed={}, succeeded={}, failed={},"
                        + " stopped={}, elapsedMs={}",
                toolContext.sessionId(), target, rounds.size(), succeeded, failed, stopped, elapsedMs);
        return payload(target, times, interval, rounds, succeeded, failed, stopped, stopReason,
                startedAt, finishedAt, elapsedMs);
    }

    /** 目标不在允许集合时抛出面向模型的拒绝原因。 */
    private ToolBase resolveTarget(Toolkit toolkit, String target) {
        if (blocked(target)) {
            throw new IllegalArgumentException("不能重复调用 " + target + "，请选择真正查询数据的只读工具");
        }
        AgentTool tool = toolkit.getTool(target);
        if (tool == null) {
            throw new IllegalArgumentException("工具 " + target + " 不存在或本轮不可用。可用的只读工具："
                    + availableReadOnlyTools(toolkit));
        }
        if (!tool.isReadOnly()) {
            throw new IllegalArgumentException("工具 " + target + " 不是只读工具，不能重复调用");
        }
        if (!(tool instanceof ToolBase base) || base.isExternalTool()) {
            throw new IllegalArgumentException("工具 " + target + " 需要人工执行，不能重复调用");
        }
        return base;
    }

    private Round callOnce(ToolBase targetTool, String toolName, Map<String, Object> args,
                           int index, long roundStart, int timeoutSeconds, int resultMaxChars) {
        String startedAt = LocalDateTime.now().format(TIME);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("index", index);
        view.put("startedAt", startedAt);
        try {
            String callId = "repeat-" + index + "-" + UUID.randomUUID().toString().substring(0, 8);
            ToolCallParam param = ToolCallParam.builder()
                    .toolUseBlock(new ToolUseBlock(callId, toolName, args))
                    .input(args)
                    .build();
            ToolResultBlock block = targetTool.callAsync(param)
                    .block(Duration.ofSeconds(timeoutSeconds));
            long durationMs = Math.max(0, (ticker.nanoTime() - roundStart) / 1_000_000L);
            view.put("durationMs", durationMs);
            if (block == null) {
                return failure(view, index, "目标工具没有返回结果");
            }
            String output = textOf(block);
            if (block.getState() == ToolResultState.ERROR) {
                return failure(view, index, output.isBlank() ? "目标工具返回错误" : output);
            }
            view.put("ok", true);
            if (output.length() > resultMaxChars) {
                view.put("result", output.substring(0, resultMaxChars) + TRUNCATED_SUFFIX);
                view.put("truncated", true);
            } else {
                view.put("result", output);
            }
            return new Round(true, view);
        } catch (Exception e) {
            long durationMs = Math.max(0, (ticker.nanoTime() - roundStart) / 1_000_000L);
            view.put("durationMs", durationMs);
            return failure(view, index, rootMessage(e));
        }
    }

    private Round failure(Map<String, Object> view, int index, String error) {
        view.put("ok", false);
        view.put("error", error);
        log.warn("repeat_tool 第 {} 次调用失败: sessionId={}, error={}",
                index, toolContext.sessionId(), error);
        return new Round(false, view);
    }

    private String payload(String target, int times, int interval, List<Map<String, Object>> rounds,
                           int succeeded, int failed, boolean stopped, String stopReason,
                           LocalDateTime startedAt, LocalDateTime finishedAt, long elapsedMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("tool", target);
        payload.put("times", times);
        payload.put("executed", rounds.size());
        payload.put("succeeded", succeeded);
        payload.put("failed", failed);
        payload.put("intervalSeconds", interval);
        payload.put("startedAt", startedAt.format(TIME));
        payload.put("finishedAt", finishedAt.format(TIME));
        payload.put("elapsedMs", elapsedMs);
        if (stopped) {
            payload.put("stopped", true);
            payload.put("stopReason", stopReason);
        }
        payload.put("rounds", rounds);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("repeat_tool 结果序列化失败: sessionId={}, error={}", toolContext.sessionId(), e.getMessage());
            return "已完成重复调用：tool=" + target + "，执行 " + rounds.size() + "/" + times
                    + " 次，成功 " + succeeded + " 次，失败 " + failed + " 次。";
        }
    }

    /** 挂起、交互、委派与计划类工具不能被重复执行。 */
    private static boolean blocked(String name) {
        return NAME.equals(name)
                || ToolNames.WAIT_FOR.equals(name)
                || AgentXScheduleTools.SCHEDULE_TASK.equals(name)
                || AgentXScheduleTools.CANCEL_SCHEDULE.equals(name)
                || name.startsWith("plan_")
                || name.startsWith("todo_")
                || name.startsWith("agent_")
                || name.startsWith("task_");
    }

    private String availableReadOnlyTools(Toolkit toolkit) {
        return toolkit.getToolNames().stream()
                .filter(name -> !blocked(name))
                .map(toolkit::getTool)
                .filter(tool -> tool != null && tool.isReadOnly())
                .filter(tool -> !(tool instanceof ToolBase base && base.isExternalTool()))
                .map(AgentTool::getName)
                .limit(30)
                .reduce((left, right) -> left + "、" + right)
                .orElse("（无）");
    }

    private static Map<String, Object> mapOf(Object raw) {
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    result.put(String.valueOf(key), value);
                }
            });
            return result;
        }
        throw new IllegalArgumentException("arguments 必须是对象");
    }

    private static int intOf(Object raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("需要整数，收到: " + raw);
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static String textOf(ToolResultBlock block) {
        StringBuilder sb = new StringBuilder();
        List<ContentBlock> output = block.getOutput();
        if (output != null) {
            for (ContentBlock content : output) {
                if (content instanceof TextBlock text && text.getText() != null) {
                    sb.append(text.getText());
                }
            }
        }
        return sb.toString();
    }

    private static String rootMessage(Throwable e) {
        Throwable cursor = e;
        while (cursor.getCause() != null && cursor.getCause() != cursor) {
            cursor = cursor.getCause();
        }
        String message = cursor.getMessage();
        return message == null || message.isBlank() ? cursor.getClass().getSimpleName() : message;
    }

    /** 可替换的时钟与休眠入口；单测用假时钟避免真实等待。 */
    interface Ticker {

        long nanoTime();

        void sleep(long millis);
    }

    private static final class SystemTicker implements Ticker {

        @Override
        public long nanoTime() {
            return System.nanoTime();
        }

        @Override
        public void sleep(long millis) {
            if (millis <= 0) {
                return;
            }
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("重复调用被中断");
            }
        }
    }

    private record Round(boolean ok, Map<String, Object> view) {
    }
}