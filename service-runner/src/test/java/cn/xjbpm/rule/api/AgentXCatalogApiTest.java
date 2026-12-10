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

import cn.xjbpm.rule.agentx.catalog.AgentXCatalogService;
import cn.xjbpm.rule.agentx.skill.AgentXSkillBridge;
import cn.xjbpm.rule.agentx.skill.AgentXSkillService;
import cn.xjbpm.rule.repository.entity.McpServerEntity;
import cn.xjbpm.rule.repository.entity.PluginEntity;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.service.McpClientManager;
import cn.xjbpm.rule.service.McpServerService;
import cn.xjbpm.rule.service.PluginConfigService;
import cn.xjbpm.rule.service.PluginRuntimeConfig;
import cn.xjbpm.rule.service.PluginService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXCatalogVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 上下文目录只返回本轮真正可用的选择项。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXCatalogApiTest {

    private final AgentXSkillService skillService = mock(AgentXSkillService.class);
    private final AgentXSkillBridge skillBridge = mock(AgentXSkillBridge.class);
    private final SiteService siteService = mock(SiteService.class);
    private final PluginService pluginService = mock(PluginService.class);
    private final PluginConfigService pluginConfigService = mock(PluginConfigService.class);
    private final McpServerService mcpServerService = mock(McpServerService.class);
    private final McpClientManager mcpClientManager = mock(McpClientManager.class);

    private AgentXCatalogApi api;

    @BeforeEach
    void setUp() {
        when(skillService.list(anyString(), anyString())).thenReturn(List.of());
        when(siteService.findPageOwned(anyString(), any(), any())).thenReturn(Page.empty());
        when(pluginService.findPage(any(), any())).thenReturn(Page.empty());
        when(mcpServerService.findPage(any(), any())).thenReturn(Page.empty());
        AgentXCatalogService catalogService = new AgentXCatalogService(skillService, skillBridge, siteService,
                pluginService, pluginConfigService, mcpServerService, mcpClientManager);
        api = new AgentXCatalogApi(catalogService);
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void skipsDisabledAndUnconfiguredPlugins() {
        when(pluginService.findPage(any(), any())).thenReturn(new PageImpl<>(List.of(
                plugin("weather", true), plugin("siliconflow-image", false), plugin("amap", true))));
        when(pluginConfigService.runtime(any(PluginEntity.class))).thenAnswer(invocation -> {
            PluginEntity plugin = invocation.getArgument(0);
            return "amap".equals(plugin.getPluginKey())
                    ? new PluginRuntimeConfig(Map.of(), List.of("apiKey"), List.of())
                    : PluginRuntimeConfig.empty();
        });

        List<AgentXCatalogVO.PluginItem> plugins = api.catalog().getData().getPlugins();

        assertEquals(1, plugins.size());
        assertEquals("weather", plugins.get(0).getPluginKey());
    }

    @Test
    void skipsDisabledSites() {
        when(siteService.findPageOwned(anyString(), any(), any())).thenReturn(new PageImpl<>(List.of(
                site("site-a", true), site("site-b", false))));

        List<AgentXCatalogVO.SiteItem> sites = api.catalog().getData().getSites();

        assertEquals(1, sites.size());
        assertEquals("site-a", sites.get(0).getSiteKey());
    }

    @Test
    void skipsDisabledAndDisconnectedMcpServers() {
        when(mcpServerService.findPage(any(), any())).thenReturn(new PageImpl<>(List.of(
                server(1L, "dbx", true), server(2L, "legacy", false), server(3L, "broken", true))));
        when(mcpClientManager.isConnected(1L)).thenReturn(true);
        when(mcpClientManager.isConnected(3L)).thenReturn(false);
        when(mcpClientManager.getToolCount(1L)).thenReturn(3);

        List<AgentXCatalogVO.McpItem> servers = api.catalog().getData().getMcpServers();

        assertEquals(1, servers.size());
        assertEquals("dbx", servers.get(0).getServerKey());
        assertEquals(3, servers.get(0).getToolCount());
    }

    private PluginEntity plugin(String key, boolean enabled) {
        PluginEntity entity = new PluginEntity();
        entity.setPluginKey(key);
        entity.setName(key);
        entity.setEnabled(enabled);
        return entity;
    }

    private SiteEntity site(String key, boolean enabled) {
        SiteEntity entity = new SiteEntity();
        entity.setSiteKey(key);
        entity.setName(key);
        entity.setEnabled(enabled);
        return entity;
    }

    private McpServerEntity server(Long id, String key, boolean enabled) {
        McpServerEntity entity = new McpServerEntity();
        entity.setId(id);
        entity.setServerKey(key);
        entity.setName(key);
        entity.setEnabled(enabled);
        return entity;
    }
}
