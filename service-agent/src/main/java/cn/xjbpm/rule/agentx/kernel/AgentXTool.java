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
package cn.xjbpm.rule.agentx.kernel;

import cn.xjbpm.rule.service.tool.ToolExecutionContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;

/**
 * AgentX 工具适配基类。
 * <p>
 * 两点约束必须由基类保证：<br>
 * 1. {@code readOnly} 显式声明——计划模式只根据该标记放行或拒绝工具，未声明会被当成写工具；
 * <br>
 * 2. 工具体在注入用户/会话上下文后执行——AgentScope 的模型流运行在 reactor 线程，
 * 登录态 ThreadLocal 不会自动带过去。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public abstract class AgentXTool extends ToolBase {

    private final AgentXToolContext context;

    protected AgentXTool(Spec spec, AgentXToolContext context) {
        super(ToolBase.builder()
                .name(spec.name())
                .description(spec.description())
                .inputSchema(spec.inputSchema())
                .readOnly(spec.readOnly())
                .concurrencySafe(spec.concurrencySafe()));
        this.context = context;
    }

    /** 工具执行体；抛异常由基类统一转成带错误码的失败结果。 */
    protected abstract String execute(Map<String, Object> input);

    @Override
    public final Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromCallable(() -> invoke(param))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /** 默认交回权限引擎；需要强制人工审批的工具覆写 {@link #permissionDecision}。 */
    @Override
    public final Mono<PermissionDecision> checkPermissions(Map<String, Object> toolInput,
                                                           PermissionContextState context) {
        return permissionDecision(toolInput, context);
    }

    protected Mono<PermissionDecision> permissionDecision(Map<String, Object> toolInput,
                                                          PermissionContextState context) {
        return Mono.just(PermissionDecision.passthrough(getName()));
    }

    private ToolResultBlock invoke(ToolCallParam param) {
        ToolUseBlock use = param.getToolUseBlock();
        try {
            String output = ToolExecutionContext.callWith(context.snapshot(), getName(),
                    () -> execute(param.getInput()));
            return ToolResultBlock.text(output == null ? "" : output)
                    .withState(ToolResultState.SUCCESS)
                    .withIdAndName(use.getId(), use.getName());
        } catch (ToolExecutionContext.MissingUserContextException e) {
            log.error("AgentX 工具缺少用户上下文: tool={}, sessionId={}", getName(), context.sessionId());
            return ToolResultBlock.error(use.getId(), "TOOL_CONTEXT_MISSING: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return ToolResultBlock.error(use.getId(), "TOOL_BAD_ARGUMENT: " + e.getMessage());
        } catch (Exception e) {
            log.error("AgentX 工具执行失败: tool={}, sessionId={}, turnId={}",
                    getName(), context.sessionId(), context.turnId(), e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResultBlock.error(use.getId(), "TOOL_ERROR: " + message);
        }
    }

    /** 工具声明；readOnly 必填，禁止依赖默认值。 */
    public record Spec(String name, String description, Map<String, Object> inputSchema,
                       boolean readOnly, boolean concurrencySafe) {

        public static Spec readOnly(String name, String description, Map<String, Object> inputSchema) {
            return new Spec(name, description, inputSchema, true, true);
        }

        public static Spec write(String name, String description, Map<String, Object> inputSchema) {
            return new Spec(name, description, inputSchema, false, false);
        }
    }
}
