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

import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.repository.entity.McpServerEntity;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.McpClientManager;
import cn.xjbpm.rule.service.McpServerService;
import cn.xjbpm.rule.service.ToolRegistryService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.McpServerVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import cn.xjbpm.rule.vo.common.PageVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import cn.xjbpm.rule.constant.Messages;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 外部 MCP 服务器管理 API
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/mcp-server")
@RequiredArgsConstructor
public class McpServerManageApi {

    private final McpServerService mcpServerService;
    private final McpClientManager mcpClientManager;
    private final ToolRegistryService toolRegistryService;
    private final KnowledgeProperties knowledgeProperties;

    @PostMapping("/page")
    public ResultVO<PageVO<McpServerVO.ListItem>> page(Pageable pageable, @RequestBody(required = false) McpServerVO.ListItem query) {
        Page<McpServerEntity> page = mcpServerService.findPage(query, pageable);
        List<McpServerVO.ListItem> voList = page.getContent().stream()
                .map(entity -> {
                    McpServerVO.ListItem item = McpServerVO.ListItem.fromEntity(entity);
                    if (item != null) {
                        item.setToolCount(mcpClientManager.getToolCount(entity.getId()));
                    }
                    return item;
                })
                .collect(Collectors.toList());
        return ResultVO.success(PageVO.of(page, voList));
    }

    @PostMapping("/detail")
    public ResultVO<McpServerVO.Detail> detail(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(mcpServerService.detail(request.getId()));
    }

    @PostMapping("/save")
    public ResultVO<String> save(@Validated @RequestBody McpServerVO.Save request) {
        Long id = mcpServerService.save(request);
        return ResultVO.success(String.valueOf(id));
    }

    @PostMapping("/delete")
    public ResultVO<String> delete(@Validated @RequestBody IDRequestVO request) {
        mcpServerService.delete(request.getId());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/toggle")
    public ResultVO<String> toggle(@Validated @RequestBody McpServerVO.ToggleRequest request) {
        mcpServerService.toggle(request.getId(), request.getEnabled());
        return ResultVO.success(Messages.OK);
    }

    @PostMapping("/test")
    public ResultVO<McpServerVO.TestResult> test(@Validated @RequestBody McpServerVO.Save request) {
        return ResultVO.success(mcpServerService.testConnectionFromSave(request));
    }

    @PostMapping("/test-existing")
    public ResultVO<McpServerVO.TestResult> testExisting(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(mcpServerService.testConnection(request.getId()));
    }

    @PostMapping("/sync-tools")
    public ResultVO<List<McpServerVO.TestResult.ToolInfo>> syncTools(@Validated @RequestBody IDRequestVO request) {
        return ResultVO.success(mcpServerService.syncTools(request.getId()));
    }

    @GetMapping("/tools/{serverId}")
    public ResultVO<List<McpServerVO.TestResult.ToolInfo>> listServerTools(@PathVariable Long serverId) {
        List<McpClientManager.ExternalToolInfo> tools = mcpClientManager.getTools(serverId);
        List<McpServerVO.TestResult.ToolInfo> result = tools.stream().map(t -> {
            McpServerVO.TestResult.ToolInfo info = new McpServerVO.TestResult.ToolInfo();
            info.setName(t.name);
            info.setDescription(t.description);
            return info;
        }).toList();
        return ResultVO.success(result);
    }

    /**
     * 获取所有可用工具列表（内置 + 外部 MCP）
     * <p>
     * 供前端动态展示当前可用的工具。
     */
    @RequireRole(RequireRole.Role.ANY)
    @GetMapping("/tools")
    public ResultVO<List<ToolInfoVO>> listAllTools() {
        List<ToolInfoVO> tools = new ArrayList<>();

        // 内置工具
        Set<String> visibleDbTools = toolRegistryService.visibleDatabaseTools();
        for (var def : cn.xjbpm.rule.service.RuleFlowToolDefinitions.allDefinitions(knowledgeProperties.isEnabled())) {
            if (cn.xjbpm.rule.service.RuleFlowToolDefinitions.DB_TOOLS.contains(def.name())
                    && !visibleDbTools.contains(def.name())) {
                continue;
            }
            ToolInfoVO vo = new ToolInfoVO();
            vo.setName(def.name());
            vo.setDescription(def.description());
            vo.setSource("BUILTIN");
            tools.add(vo);
        }

        // 外部 MCP 工具
        for (var dto : toolRegistryService.getExternalToolInfoList()) {
            ToolInfoVO vo = new ToolInfoVO();
            vo.setName(dto.getFullName());
            vo.setDescription(dto.getDescription());
            vo.setSource("EXTERNAL");
            vo.setServerKey(dto.getServerKey());
            tools.add(vo);
        }

        // 普通用户只看到自己可用的工具
        if (!UserContext.isAdmin()) {
            tools.removeIf(tool -> !ToolRegistryService.USER_TOOL_NAMES.contains(tool.getName()));
        }

        return ResultVO.success(tools);
    }

    @Data
    public static class ToolInfoVO {
        private String name;
        private String description;
        /** BUILTIN / EXTERNAL */
        private String source;
        /** 外部工具时有值，表示所属 serverKey */
        private String serverKey;
    }
}
