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
package cn.xjbpm.rule.agentx.tools.plugin;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.tools.platform.AgentXMcpBridge;
import cn.xjbpm.rule.service.PluginService;
import cn.xjbpm.rule.service.PluginToolExecutor;
import cn.xjbpm.rule.service.PluginToolInfo;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 插件工具目录：把已启用插件的工具按本轮授权注册进来。
 * <p>
 * 插件由平台管理员统一启用与配置，登录用户均可选用；
 * 本轮选择里的 pluginKeys 非空时只注册所选插件。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXPluginToolCatalog {

    private final PluginService pluginService;
    private final PluginToolExecutor pluginToolExecutor;

    public void register(Toolkit toolkit, AgentXToolContext context) {
        if (context.snapshot().user() == null) {
            return;
        }
        List<PluginToolInfo> tools = pluginService.getEnabledPluginTools();
        int registered = 0;
        for (PluginToolInfo info : tools) {
            if (!context.selection().allowsPlugin(info.getPluginKey())) {
                continue;
            }
            toolkit.registerAgentTool(new PluginAgentXTool(context, pluginToolExecutor, info));
            registered++;
        }
        if (registered > 0) {
            log.debug("AgentX 注册插件工具 {} 个，sessionId={}", registered, context.sessionId());
        }
    }

    /** 单个插件工具：执行按 pluginKey + 原始工具名路由，不走前缀推断。 */
    static final class PluginAgentXTool extends AgentXTool {

        private final PluginToolExecutor executor;
        private final PluginToolInfo info;

        PluginAgentXTool(AgentXToolContext context, PluginToolExecutor executor, PluginToolInfo info) {
            super(spec(info), context);
            this.executor = executor;
            this.info = info;
        }

        /** 只有插件显式声明 readOnly 才按只读注册；缺省仍按写工具处理。 */
        private static Spec spec(PluginToolInfo info) {
            Map<String, Object> schema = schema(info);
            return info.isReadOnly()
                    ? Spec.readOnly(info.getFullName(), info.getDescription(), schema)
                    : Spec.write(info.getFullName(), info.getDescription(), schema);
        }

        @Override
        protected String execute(Map<String, Object> input) {
            return AgentXMcpBridge.call(
                    (exchange, args) -> executor.execute(info.getPluginKey(), info.getToolName(), args), input);
        }

        private static Map<String, Object> schema(PluginToolInfo info) {
            Map<String, Object> properties = new LinkedHashMap<>();
            if (info.getProperties() != null) {
                properties.putAll(info.getProperties());
            }
            properties.put("fileName", Map.of(
                    "type", "string",
                    "description", "可选。为本次产出的文件取 2-6 字中文短名；不产出文件的工具忽略"));
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", properties);
            if (info.getRequired() != null && !info.getRequired().isEmpty()) {
                schema.put("required", info.getRequired());
            }
            return schema;
        }
    }
}
