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

import cn.xjbpm.rule.agentx.kernel.AgentXTool;
import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.service.PluginService;
import cn.xjbpm.rule.service.PluginToolInfo;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.vo.AgentXToolVO;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工具清单：分组映射、只读标记、DDL 强制审批、插件元数据、外部 MCP 缺省按写工具、按管理员缓存。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXToolDescriptorServiceTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void descriptorMapsGroupsAndReadOnlyFlags() {
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));
        AgentXToolDescriptorService service = new AgentXToolDescriptorService(factory(), pluginService());

        AgentXToolVO.Catalog payload = service.describe();

        List<AgentXToolVO.Group> groupViews = payload.getGroups();
        assertEquals(2, groupViews.size());
        AgentXToolVO.Group base = groupViews.get(0);
        assertEquals("基础工具", base.getGroup());
        List<AgentXToolVO.ToolItem> baseTools = base.getTools();
        assertEquals(2, baseTools.size());
        assertEquals("alpha_read", baseTools.get(0).getName());
        assertTrue(baseTools.get(0).isReadOnly());
        assertEquals("读取工具", baseTools.get(0).getDescription());
        assertFalse(baseTools.get(1).isReadOnly());
        assertFalse(baseTools.get(0).isAlwaysApproval());
        assertNull(baseTools.get(0).getPluginKey(), "普通工具不带插件元数据");

        AgentXToolVO.Group platform = groupViews.get(1);
        AgentXToolVO.ToolItem ddl = platform.getTools().get(0);
        assertEquals("execute_db_ddl", ddl.getName());
        assertTrue(ddl.isAlwaysApproval(), "DDL 永远标记为强制审批");
        assertFalse(ddl.isReadOnly());
    }

    @Test
    void defaultApprovalToolsAreWriteToolsSorted() {
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));

        AgentXToolVO.Catalog payload = new AgentXToolDescriptorService(factory(), pluginService()).describe();

        assertEquals(List.of("beta_write", "execute_db_ddl", "mcp_ext_tool"),
                payload.getDefaultApprovalTools());
    }

    @Test
    void schemaOnlyExternalToolsCountAsWriteTools() {
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));

        AgentXToolVO.Catalog payload = new AgentXToolDescriptorService(factory(), pluginService()).describe();

        assertTrue(payload.getDefaultApprovalTools().contains("mcp_ext_tool"),
                "外部 MCP 工具不在 Toolkit 时按写工具处理，避免漏审批");
    }

    @Test
    void pluginToolsCarryPluginMetadata() {
        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));
        AgentXToolkitFactory factory = mock(AgentXToolkitFactory.class);
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new FakeTool("alpha_read", "读取工具", true));
        toolkit.registerAgentTool(new FakeTool("plugin_demo_run", "执行插件任务", false));
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("基础工具", List.of("alpha_read"));
        groups.put("插件", List.of("plugin_demo_run"));
        when(factory.buildBundle(any())).thenReturn(new AgentXToolkitFactory.Bundle(toolkit, groups));
        PluginService pluginService = pluginService();
        when(pluginService.getEnabledPluginTools()).thenReturn(List.of(
                new PluginToolInfo("plugin_demo_run", "demo", "演示插件", "run", "执行插件任务",
                        Map.of(), List.of(), false)));

        AgentXToolVO.ToolItem pluginTool = new AgentXToolDescriptorService(factory, pluginService)
                .describe().getGroups().get(1).getTools().get(0);

        assertEquals("demo", pluginTool.getPluginKey());
        assertEquals("演示插件", pluginTool.getPluginName());
        assertFalse(pluginTool.isReadOnly());
    }

    @Test
    void describeIsCachedPerAdminAndPerUser() {
        AgentXToolkitFactory factory = factory();
        PluginService pluginService = pluginService();
        AgentXToolDescriptorService service = new AgentXToolDescriptorService(factory, pluginService);

        UserContext.setCurrent(new UserContext.CurrentUser("admin", "ADMIN", true));
        service.describe();
        service.describe();
        verify(factory, times(1)).buildBundle(any());

        UserContext.setCurrent(new UserContext.CurrentUser("alice", "USER", false));
        service.describe();
        service.describe();
        verify(factory, times(2)).buildBundle(any());

        UserContext.setCurrent(new UserContext.CurrentUser("bob", "USER", false));
        service.describe();
        verify(factory, times(3)).buildBundle(any());
    }

    private static PluginService pluginService() {
        PluginService pluginService = mock(PluginService.class);
        when(pluginService.getEnabledPluginTools()).thenReturn(List.of());
        return pluginService;
    }

    private static AgentXToolkitFactory factory() {
        AgentXToolkitFactory factory = mock(AgentXToolkitFactory.class);
        Toolkit toolkit = new Toolkit();
        toolkit.registerAgentTool(new FakeTool("alpha_read", "读取工具", true));
        toolkit.registerAgentTool(new FakeTool("beta_write", "写入工具", false));
        toolkit.registerAgentTool(new FakeTool("execute_db_ddl", "表结构变更", false));
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("基础工具", List.of("alpha_read", "beta_write"));
        groups.put("平台工具", List.of("execute_db_ddl", "mcp_ext_tool"));
        when(factory.buildBundle(any())).thenReturn(new AgentXToolkitFactory.Bundle(toolkit, groups));
        return factory;
    }

    private static final class FakeTool extends AgentXTool {

        FakeTool(String name, String description, boolean readOnly) {
            super(new Spec(name, description, Map.of("type", "object", "properties", Map.of()),
                            readOnly, readOnly),
                    AgentXToolContext.capture("s1", "t1", cn.xjbpm.rule.agentx.kernel.AgentXSelection.empty()));
        }

        @Override
        protected String execute(Map<String, Object> input) {
            return "ok";
        }
    }
}
