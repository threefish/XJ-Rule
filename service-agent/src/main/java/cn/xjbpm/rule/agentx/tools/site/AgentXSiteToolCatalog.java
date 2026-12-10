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
package cn.xjbpm.rule.agentx.tools.site;

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.tools.platform.AgentXMcpBridge;
import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.mcp.tool.SiteDataToolHandler;
import cn.xjbpm.rule.mcp.tool.SiteToolHandler;
import cn.xjbpm.rule.service.RuleFlowToolDefinitions;
import io.agentscope.core.tool.Toolkit;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * 站点工具目录。
 * <p>
 * 复用 {@link SiteToolHandler} 与 {@link SiteDataToolHandler}：站点归属、
 * 访问码与磁盘配额全部由处理器按当前用户校验。这里只声明只读属性、复用既有
 * schema，并叠加本轮选择限制（选了站点就只操作所选站点）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXSiteToolCatalog {

    private static final Set<String> READ_ONLY = Set.of(
            ToolNames.LIST_SITES, ToolNames.READ_SITE_FILE, ToolNames.LIST_SITE_FILES,
            ToolNames.QUERY_SITE_RECORDS, ToolNames.AGGREGATE_SITE_RECORDS);

    private static final Set<String> WRITE = Set.of(
            ToolNames.CREATE_SITE, ToolNames.WRITE_SITE_FILE, ToolNames.DELETE_SITE_FILE, ToolNames.UPDATE_SITE,
            ToolNames.SAVE_SITE_FORM, ToolNames.REMOVE_SITE_FORM);

    private static final Map<String, RuleFlowToolDefinitions.ToolDef> DEFINITIONS = definitions();

    private final SiteToolHandler siteToolHandler;
    private final SiteDataToolHandler siteDataToolHandler;

    public void register(Toolkit toolkit, AgentXToolContext context) {
        Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers =
                handlers();
        for (Map.Entry<String, RuleFlowToolDefinitions.ToolDef> entry : DEFINITIONS.entrySet()) {
            RuleFlowToolDefinitions.ToolDef def = entry.getValue();
            BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler =
                    handlers.get(entry.getKey());
            if (handler == null) {
                continue;
            }
            toolkit.registerAgentTool(new SiteAgentXTool(context, def, handler, READ_ONLY.contains(entry.getKey())));
        }
    }

    private Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers() {
        Map<String, BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult>> handlers =
                new LinkedHashMap<>();
        handlers.put(ToolNames.LIST_SITES, siteToolHandler::listSites);
        handlers.put(ToolNames.CREATE_SITE, siteToolHandler::createSite);
        handlers.put(ToolNames.WRITE_SITE_FILE, siteToolHandler::writeSiteFile);
        handlers.put(ToolNames.READ_SITE_FILE, siteToolHandler::readSiteFile);
        handlers.put(ToolNames.LIST_SITE_FILES, siteToolHandler::listSiteFiles);
        handlers.put(ToolNames.DELETE_SITE_FILE, siteToolHandler::deleteSiteFile);
        handlers.put(ToolNames.UPDATE_SITE, siteToolHandler::updateSite);
        handlers.put(ToolNames.SAVE_SITE_FORM, siteDataToolHandler::saveSiteForm);
        handlers.put(ToolNames.REMOVE_SITE_FORM, siteDataToolHandler::removeSiteForm);
        handlers.put(ToolNames.QUERY_SITE_RECORDS, siteDataToolHandler::querySiteRecords);
        handlers.put(ToolNames.AGGREGATE_SITE_RECORDS, siteDataToolHandler::aggregateSiteRecords);
        return handlers;
    }

    private static Map<String, RuleFlowToolDefinitions.ToolDef> definitions() {
        Map<String, RuleFlowToolDefinitions.ToolDef> result = new LinkedHashMap<>();
        for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions(true)) {
            if (READ_ONLY.contains(def.name()) || WRITE.contains(def.name())) {
                result.put(def.name(), def);
            }
        }
        return Map.copyOf(result);
    }

    static final class SiteAgentXTool extends AgentXTool {

        private final BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler;
        private final AgentXToolContext context;

        SiteAgentXTool(AgentXToolContext context, RuleFlowToolDefinitions.ToolDef def,
                       BiFunction<McpSyncServerExchange, Map<String, Object>, McpSchema.CallToolResult> handler,
                       boolean readOnly) {
            super(spec(def, readOnly), context);
            this.context = context;
            this.handler = handler;
        }

        @Override
        protected String execute(Map<String, Object> input) {
            Object siteKey = input == null ? null : input.get("siteKey");
            if (siteKey != null && !String.valueOf(siteKey).isBlank()
                    && !context.selection().allowsSite(String.valueOf(siteKey))) {
                throw new IllegalArgumentException("本轮未选择该站点: " + siteKey);
            }
            return AgentXMcpBridge.call(handler, input);
        }

        private static Spec spec(RuleFlowToolDefinitions.ToolDef def, boolean readOnly) {
            Map<String, Object> schema = new LinkedHashMap<>();
            schema.put("type", "object");
            schema.put("properties", def.properties());
            if (def.required() != null && !def.required().isEmpty()) {
                schema.put("required", def.required());
            }
            return readOnly
                    ? Spec.readOnly(def.name(), def.description(), schema)
                    : Spec.write(def.name(), def.description(), schema);
        }
    }
}
