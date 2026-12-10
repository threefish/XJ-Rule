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
package cn.xjbpm.rule.agentx.tools;

import cn.xjbpm.rule.agentx.kernel.AgentXSelection;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.service.PluginService;
import cn.xjbpm.rule.service.PluginToolInfo;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXToolVO;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具清单：给选择性审批面板提供分组、只读标记与默认审批集。
 * <p>
 * 直接复用运行时工具组装逻辑（{@link AgentXToolkitFactory#buildBundle}），不维护平行清单；
 * 结果按用户维度缓存 30 秒（管理员共享一份），数据源/插件/MCP 动态变化由 TTL 兜底。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentXToolDescriptorService {

    private static final long CACHE_TTL_MILLIS = 30_000;

    private final AgentXToolkitFactory toolkitFactory;
    private final PluginService pluginService;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public AgentXToolVO.Catalog describe() {
        // DB 工具按用户的数据源权限下发，普通用户不能共用缓存
        String cacheKey = UserContext.isAdmin() ? "admin" : "user:" + UserContext.stamp();
        CacheEntry cached = cache.get(cacheKey);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.createdAt() < CACHE_TTL_MILLIS) {
            return cached.payload();
        }
        AgentXToolVO.Catalog payload = build();
        cache.put(cacheKey, new CacheEntry(payload, now));
        return payload;
    }

    /** 工具名 → 中文短名，与 {@link #describe()} 共用同一份缓存。 */
    public Map<String, String> labels() {
        return describe().getLabels();
    }

    private AgentXToolVO.Catalog build() {
        AgentXToolContext context = AgentXToolContext.capture(null, null, AgentXSelection.empty());
        AgentXToolkitFactory.Bundle bundle = toolkitFactory.buildBundle(context);
        Toolkit toolkit = bundle.toolkit();
        Map<String, String> descriptions = new HashMap<>();
        for (ToolSchema schema : toolkit.getToolSchemas()) {
            descriptions.put(schema.getName(), schema.getDescription());
        }
        // 插件能力以工具形式注册；管理页按插件分组展示同一份工具清单，不另设插件授权口径
        Map<String, PluginToolInfo> pluginTools = pluginToolsByFullName(toolkit);

        List<AgentXToolVO.Group> groups = new ArrayList<>();
        List<String> defaultApprovalTools = new ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : bundle.groups().entrySet()) {
            List<AgentXToolVO.ToolItem> tools = new ArrayList<>();
            for (String name : entry.getValue()) {
                AgentTool tool = toolkit.getTool(name);
                boolean readOnly = tool != null && tool.isReadOnly();
                String label = AgentXToolLabels.label(name, descriptions.get(name));
                labels.put(name, label);
                AgentXToolVO.ToolItem view = new AgentXToolVO.ToolItem();
                view.setName(name);
                view.setLabel(label);
                view.setDescription(descriptions.getOrDefault(name, ""));
                view.setReadOnly(readOnly);
                view.setAlwaysApproval(AgentXPermissionPolicy.DDL_TOOL.equals(name));
                PluginToolInfo pluginInfo = pluginTools.get(name);
                if (pluginInfo != null) {
                    view.setPluginKey(pluginInfo.getPluginKey());
                    view.setPluginName(pluginInfo.getPluginName());
                }
                tools.add(view);
                if (!readOnly) {
                    defaultApprovalTools.add(name);
                }
            }
            AgentXToolVO.Group group = new AgentXToolVO.Group();
            group.setGroup(entry.getKey());
            group.setLabel(entry.getKey());
            group.setTools(tools);
            groups.add(group);
        }
        defaultApprovalTools.sort(String::compareTo);
        labels.putAll(AgentXToolLabels.frameworkLabels());

        AgentXToolVO.Catalog payload = new AgentXToolVO.Catalog();
        payload.setGroups(groups);
        payload.setDefaultApprovalTools(defaultApprovalTools);
        payload.setLabels(labels);
        log.debug("生成工具清单: groups={}, tools={}, defaultApproval={}",
                groups.size(), descriptions.size(), defaultApprovalTools.size());
        return payload;
    }

    /** 插件工具元数据：仅当工具集里存在插件前缀工具时才查询，避免无谓解析。 */
    private Map<String, PluginToolInfo> pluginToolsByFullName(Toolkit toolkit) {
        boolean hasPluginTool = toolkit.getToolNames().stream()
                .anyMatch(name -> name.startsWith("plugin_"));
        if (!hasPluginTool) {
            return Map.of();
        }
        Map<String, PluginToolInfo> result = new HashMap<>();
        try {
            for (PluginToolInfo info : pluginService.getEnabledPluginTools()) {
                result.put(info.getFullName(), info);
            }
        } catch (Exception e) {
            log.warn("AgentX 工具清单查询插件分组失败: {}", e.getMessage());
        }
        return result;
    }

    private record CacheEntry(AgentXToolVO.Catalog payload, long createdAt) {
    }
}
