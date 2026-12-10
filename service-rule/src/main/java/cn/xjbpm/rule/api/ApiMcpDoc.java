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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.mcp.config.McpServerProperties;
import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.RuleFlowToolDefinitions;
import cn.xjbpm.rule.vo.common.ResultVO;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * MCP 服务文档 API
 * <p>
 * 供前端 McpDoc 页面动态获取 MCP Server 实际注册的工具列表，
 * 避免文档硬编码工具数量导致增删工具后文档过期。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/mcp-doc")
@RequiredArgsConstructor
public class ApiMcpDoc {

    private final McpServerProperties mcpServerProperties;
    private final KnowledgeProperties knowledgeProperties;

    /**
     * 获取 MCP Server 注册的工具列表（与 McpServerConfig 注册逻辑相同的白名单与开关过滤）
     */
    @GetMapping("/registered-tools")
    public ResultVO<List<RegisteredToolVO>> registeredTools() {
        List<RegisteredToolVO> tools = new ArrayList<>();
        for (RuleFlowToolDefinitions.ToolDef def : RuleFlowToolDefinitions.allDefinitions(knowledgeProperties.isEnabled())) {
            if (!RuleFlowToolDefinitions.MCP_EXPOSED_TOOLS.contains(def.name())) {
                continue;
            }
            if (!mcpServerProperties.isExecuteEnabled() && RuleFlowToolDefinitions.EXECUTE_TOOLS.contains(def.name())) {
                continue;
            }
            RegisteredToolVO vo = new RegisteredToolVO();
            vo.setName(def.name());
            vo.setDescription(def.description());
            vo.setCategory(categoryOf(def.name()));
            vo.setParams(toParamVOs(def.properties(), def.required()));
            tools.add(vo);
        }
        return ResultVO.success(tools);
    }

    private String categoryOf(String name) {
        if (RuleFlowToolDefinitions.EXECUTE_TOOLS.contains(name)) {
            return "execute";
        }
        if (RuleFlowToolDefinitions.MANAGE_TOOLS.contains(name)) {
            return "manage";
        }
        if (RuleFlowToolDefinitions.LOG_TOOLS.contains(name)) {
            return "log";
        }
        if (RuleFlowToolDefinitions.KNOWLEDGE_TOOLS.contains(name)) {
            return "knowledge";
        }
        return "always";
    }

    private List<ToolParamVO> toParamVOs(Map<String, Object> properties, List<String> required) {
        List<ToolParamVO> params = new ArrayList<>();
        for (Map.Entry<String, Object> entry : properties.entrySet()) {
            ToolParamVO param = new ToolParamVO();
            param.setName(entry.getKey());
            param.setRequired(required != null && required.contains(entry.getKey()));
            if (entry.getValue() instanceof Map<?, ?> defMap) {
                Object type = defMap.get("type");
                Object desc = defMap.get("description");
                param.setType(type != null ? type.toString() : "");
                param.setDescription(desc != null ? desc.toString() : "");
            }
            params.add(param);
        }
        return params;
    }

    @Data
    public static class RegisteredToolVO {
        private String name;
        private String description;
        /** execute / manage / log / knowledge / always */
        private String category;
        private List<ToolParamVO> params;
    }

    @Data
    public static class ToolParamVO {
        private String name;
        private String type;
        private String description;
        private boolean required;
    }
}
