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
package cn.xjbpm.rule.agentx.catalog;

import cn.xjbpm.rule.agentx.skill.AgentXSkillBridge;
import cn.xjbpm.rule.agentx.skill.AgentXSkillItem;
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
import cn.xjbpm.rule.vo.AgentXCatalogVO;
import cn.xjbpm.rule.vo.McpServerVO;
import cn.xjbpm.rule.vo.PluginVO;
import cn.xjbpm.rule.vo.SiteVO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 上下文选择器数据：技能、站点、插件、外部 MCP。
 * <p>
 * 插件对所有登录用户开放（平台管理员负责启用与配置）；外部 MCP 仍属平台级配置，仅管理员可见；
 * 站点只列本人名下；技能个人在前、全局补充，同名以个人为准。这里只提供只读选择项，管理仍在平台页面。
 * 选择项必须是本轮真正可用的：禁用或必填配置缺失的插件、禁用或未连上的外部 MCP 不返回，
 * 否则用户选了也不会注册任何工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
public class AgentXCatalogService {

    private final AgentXSkillService skillService;
    private final AgentXSkillBridge skillBridge;
    private final SiteService siteService;
    private final PluginService pluginService;
    private final PluginConfigService pluginConfigService;
    private final McpServerService mcpServerService;
    private final McpClientManager mcpClientManager;

    public AgentXCatalogVO.Catalog catalog(String username, boolean admin) {
        AgentXCatalogVO.Catalog catalog = new AgentXCatalogVO.Catalog();
        catalog.setAdmin(admin);
        catalog.setSkills(skills(username));
        catalog.setSites(sites(username));
        catalog.setPlugins(plugins());
        catalog.setMcpServers(admin ? mcpServers() : List.of());
        return catalog;
    }

    private List<AgentXCatalogVO.SkillItem> skills(String username) {
        skillBridge.syncUser(username);
        List<AgentXCatalogVO.SkillItem> result = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (AgentXSkillItem item : personalFirst(username)) {
            if (!seen.add(item.name())) {
                continue;
            }
            AgentXCatalogVO.SkillItem view = new AgentXCatalogVO.SkillItem();
            view.setName(item.name());
            view.setDisplayName(item.displayName());
            view.setDescription(item.description());
            view.setScope(item.scope());
            view.setBuiltin(Boolean.TRUE.equals(item.builtin()));
            result.add(view);
        }
        return result;
    }

    private List<AgentXSkillItem> personalFirst(String username) {
        List<AgentXSkillItem> result = new ArrayList<>();
        result.addAll(skillService.list(username, "PERSONAL"));
        result.addAll(skillService.list(username, "GLOBAL"));
        return result;
    }

    private List<AgentXCatalogVO.SiteItem> sites(String username) {
        List<AgentXCatalogVO.SiteItem> result = new ArrayList<>();
        for (SiteEntity site : siteService.findPageOwned(username, new SiteVO.ListItem(),
                PageRequest.of(0, 200)).getContent()) {
            if (!Boolean.TRUE.equals(site.getEnabled())) {
                continue;
            }
            AgentXCatalogVO.SiteItem view = new AgentXCatalogVO.SiteItem();
            view.setSiteKey(site.getSiteKey());
            view.setName(site.getName());
            result.add(view);
        }
        return result;
    }

    private List<AgentXCatalogVO.PluginItem> plugins() {
        List<AgentXCatalogVO.PluginItem> result = new ArrayList<>();
        for (PluginEntity plugin : pluginService.findPage(new PluginVO.ListItem(),
                PageRequest.of(0, 200)).getContent()) {
            if (!Boolean.TRUE.equals(plugin.getEnabled())) {
                continue;
            }
            PluginRuntimeConfig runtime = pluginConfigService.runtime(plugin);
            if (!runtime.ready()) {
                continue;
            }
            AgentXCatalogVO.PluginItem view = new AgentXCatalogVO.PluginItem();
            view.setPluginKey(plugin.getPluginKey());
            view.setName(plugin.getName());
            view.setDescription(plugin.getDescription());
            view.setEnabled(true);
            result.add(view);
        }
        return result;
    }

    private List<AgentXCatalogVO.McpItem> mcpServers() {
        List<AgentXCatalogVO.McpItem> result = new ArrayList<>();
        for (McpServerEntity server : mcpServerService.findPage(new McpServerVO.ListItem(),
                PageRequest.of(0, 100)).getContent()) {
            if (!Boolean.TRUE.equals(server.getEnabled()) || !mcpClientManager.isConnected(server.getId())) {
                continue;
            }
            AgentXCatalogVO.McpItem view = new AgentXCatalogVO.McpItem();
            view.setServerKey(server.getServerKey());
            view.setName(server.getName());
            view.setEnabled(true);
            view.setToolCount(mcpClientManager.getToolCount(server.getId()));
            result.add(view);
        }
        return result;
    }
}
