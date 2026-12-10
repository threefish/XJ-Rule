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
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.repository.entity.AgentXJobEntity;
import cn.xjbpm.rule.service.tool.ProbeCondition;
import cn.xjbpm.rule.service.tool.WaitForTool;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.ToolSuspendException;
import io.agentscope.core.tool.Toolkit;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 等待工具：登记等待作业后挂起本轮，由扫描器按间隔探测，满足条件后回到同一轮次。
 * <p>
 * 探测工具必须是本轮可用的只读工具；写工具与外部工具不能作为探针，
 * 否则后台探测会绕过审批并产生副作用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public final class AgentXWaitForTool extends ToolBase {

    public static final String NAME = ToolNames.WAIT_FOR;

    private final AgentXToolContext context;
    private final AgentXProperties properties;
    private final AgentXScheduleService scheduleService;
    private final AgentXToolkitFactory toolkitFactory;

    public AgentXWaitForTool(AgentXToolContext context, AgentXProperties properties,
                             AgentXScheduleService scheduleService, AgentXToolkitFactory toolkitFactory) {
        super(toolBuilder());
        this.context = context;
        this.properties = properties;
        this.scheduleService = scheduleService;
        this.toolkitFactory = toolkitFactory;
    }

    private static ToolBase.Builder toolBuilder() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("tool", Map.of("type", "string",
                "description", "用于轮询的只读工具名，如 query_db、fetch_url"));
        properties.put("arguments", Map.of("type", "object",
                "description", "探测工具的全部入参"));
        properties.put("until", Map.of("type", "object",
                "description", "等待成立的条件，如 {\"path\":\"$.status\",\"op\":\"eq\",\"value\":\"DONE\"}",
                "properties", Map.of(
                        "path", Map.of("type", "string", "description", "结果路径，$ 开头"),
                        "op", Map.of("type", "string",
                                "description", "eq/ne/in/notIn/contains/regex/exists/notExists/lt/lte/gt/gte"),
                        "value", Map.of("description", "比较值"))));
        properties.put("failIf", Map.of("type", "object",
                "description", "可选，命中即判定等待失败的条件，结构同 until"));
        properties.put("intervalSeconds", Map.of("type", "integer",
                "description", "探测间隔 5-60 秒，默认 10"));
        properties.put("maxWaitSeconds", Map.of("type", "integer",
                "description", "最长等待秒数，超过按截止处理"));
        properties.put("reason", Map.of("type", "string",
                "description", "等待原因，一句话说明在等什么"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("tool", "until"));
        return ToolBase.builder()
                .name(NAME)
                .description("等待外部任务完成：登记后本轮挂起，服务端按间隔调用指定只读工具探测，"
                        + "条件满足/失败/超时后自动回到本轮继续。"
                        + "仅当任务确实需要等待时调用；已知很快完成的任务不要用。")
                .inputSchema(schema)
                .readOnly(false)
                .concurrencySafe(false)
                .externalTool(true);
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        String toolCallId = param.getToolUseBlock() == null ? null : param.getToolUseBlock().getId();
        try {
            WaitForTool spec = WaitForTool.parse(param.getInput(), properties.getJobMaxWaitSeconds(),
                    properties.getJobDefaultIntervalSeconds());
            String invalid = validateProbe(spec.probeTool());
            if (invalid != null) {
                return Mono.just(ToolResultBlock.error(toolCallId, "TOOL_BAD_ARGUMENT: " + invalid));
            }
            AgentXScheduleService.WaitSpec waitSpec = new AgentXScheduleService.WaitSpec(
                    spec.probeTool(), spec.probeArgs(), spec.until(), spec.failIf(),
                    spec.intervalSeconds(), spec.maxWaitSeconds(), spec.reason());
            AgentXJobEntity job = scheduleService.createWait(context, waitSpec, toolCallId);
            log.info("wait_for 挂起本轮: sessionId={}, turnId={}, jobId={}, probe={}",
                    context.sessionId(), context.turnId(), job.getJobId(), job.getProbeTool());
            return Mono.error(new ToolSuspendException());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return Mono.just(ToolResultBlock.error(toolCallId, "TOOL_BAD_ARGUMENT: " + e.getMessage()));
        } catch (Exception e) {
            log.error("wait_for 登记失败: sessionId={}, turnId={}", context.sessionId(), context.turnId(), e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return Mono.just(ToolResultBlock.error(toolCallId, "TOOL_ERROR: " + message));
        }
    }

    /** 返回 null 表示可用；否则给出面向模型的拒绝原因。 */
    private String validateProbe(String probeTool) {
        if (NAME.equals(probeTool) || AgentXRepeatTool.NAME.equals(probeTool)
                || AgentXScheduleTools.SCHEDULE_TASK.equals(probeTool)
                || AgentXScheduleTools.CANCEL_SCHEDULE.equals(probeTool)) {
            return "不能用 " + probeTool + " 作为探测工具，请选择真正查询外部状态的只读工具";
        }
        Toolkit toolkit = toolkitFactory.build(context);
        AgentTool tool = toolkit.getTool(probeTool);
        if (tool == null) {
            return "工具 " + probeTool + " 不存在或本轮不可用。可用的只读工具："
                    + availableReadOnlyTools(toolkit);
        }
        if (!tool.isReadOnly()) {
            return "工具 " + probeTool + " 不是只读工具，不能用于轮询探测";
        }
        if (tool instanceof ToolBase base && base.isExternalTool()) {
            return "工具 " + probeTool + " 需要人工执行，不能用于轮询探测";
        }
        return null;
    }

    private String availableReadOnlyTools(Toolkit toolkit) {
        return toolkit.getToolNames().stream()
                .map(toolkit::getTool)
                .filter(tool -> tool != null && tool.isReadOnly())
                .map(AgentTool::getName)
                .limit(30)
                .reduce((left, right) -> left + "、" + right)
                .orElse("（无）");
    }
}
