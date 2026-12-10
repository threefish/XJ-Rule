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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.constant.ToolNames;
import cn.xjbpm.rule.mcp.tool.DbToolHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 平台工具元数据服务。
 * <p>
 * 为「MCP 配置」页面提供内置数据库工具可见性与外部 MCP 工具清单；
 * 工具的实际注册由各能力目录（AgentXPlatformToolCatalog 等）自行完成。
 */
@Slf4j
@Service
public class ToolRegistryService {

    /**
     * 普通用户可用的工具白名单。
     * <p>
     * 规则流、凭据、执行日志、节点元数据、Git、外部 MCP、插件工具均不对普通用户开放。
     * 消息推送与站点工具只操作当前用户自己名下的数据，
     * 管理员在对话中同样只用自己的消息通道与站点。
     * 知识库工具随 knowledgeEnabled 注册，关闭时自然不会出现在这里。
     */
    public static final Set<String> USER_TOOL_NAMES = Set.of(
            ToolNames.READ_UPLOADED_FILE, ToolNames.LIST_UPLOADED_FILES, ToolNames.WRITE_FILE, ToolNames.DOWNLOAD_FILE,
            ToolNames.FETCH_URL, ToolNames.READ_CACHED_PAGE, ToolNames.VISION_UNDERSTAND, ToolNames.BAIDU_OCR,
            ToolNames.GET_CURRENT_TIME, ToolNames.PDF_TO_IMAGE, ToolNames.PDF_READ_TEXT,
            ToolNames.SEARCH_KNOWLEDGE, ToolNames.LIST_KNOWLEDGE_BASES,
            ToolNames.SEND_MESSAGE, ToolNames.LIST_MESSAGE_CHANNELS,
            ToolNames.LIST_SITES, ToolNames.CREATE_SITE, ToolNames.WRITE_SITE_FILE, ToolNames.READ_SITE_FILE,
            ToolNames.LIST_SITE_FILES, ToolNames.DELETE_SITE_FILE, ToolNames.UPDATE_SITE,
            ToolNames.SAVE_SITE_FORM, "list_site_forms", ToolNames.REMOVE_SITE_FORM,
            ToolNames.QUERY_SITE_RECORDS, ToolNames.AGGREGATE_SITE_RECORDS,
            ToolNames.LIST_DB_CONNECTIONS, ToolNames.LIST_DB_TABLES, ToolNames.DESCRIBE_DB_TABLE,
            ToolNames.QUERY_DB, ToolNames.EXECUTE_DB_WRITE, ToolNames.EXECUTE_DB_DDL
    );

    private final DbToolHandler dbHandler;
    private final McpClientManager mcpClientManager;

    public ToolRegistryService(DbToolHandler dbHandler, McpClientManager mcpClientManager) {
        this.dbHandler = dbHandler;
        this.mcpClientManager = mcpClientManager;
    }

    /**
     * 当前用户可见的数据库工具（由数据源开关与普通用户权限决定），供工具列表复用
     */
    public Set<String> visibleDatabaseTools() {
        return dbHandler.visibleToolNames();
    }

    /**
     * 获取外部 MCP 工具信息列表（供 API 返回给前端）
     */
    public List<ExternalToolInfoDTO> getExternalToolInfoList() {
        List<ExternalToolInfoDTO> result = new ArrayList<>();
        for (var entry : mcpClientManager.getToolCache().entrySet()) {
            Long serverId = entry.getKey();
            String serverKey = mcpClientManager.findServerKey(serverId);
            if (serverKey == null) continue;
            for (McpClientManager.ExternalToolInfo tool : entry.getValue()) {
                result.add(new ExternalToolInfoDTO(
                        "mcp_" + serverKey + "_" + tool.name,
                        "[MCP:" + serverKey + "] " + (tool.description != null ? tool.description : tool.name),
                        serverKey,
                        tool.name
                ));
            }
        }
        return result;
    }

}
