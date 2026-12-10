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

import cn.xjbpm.rule.agentx.kernel.AgentXToolContext;
import cn.xjbpm.rule.service.PluginToolExecutor;
import cn.xjbpm.rule.service.PluginToolInfo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 插件工具只读标记：只有插件定义显式声明 readOnly 才按只读注册。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXPluginToolCatalogTest {

    @Test
    void readOnlyMetadataMarksPluginToolReadOnly() {
        AgentXPluginToolCatalog.PluginAgentXTool tool = tool("search", true);

        assertTrue(tool.isReadOnly());
        assertTrue(tool.isConcurrencySafe());
    }

    @Test
    void pluginToolDefaultsToWrite() {
        assertFalse(tool("run", false).isReadOnly());
    }

    private AgentXPluginToolCatalog.PluginAgentXTool tool(String toolName, boolean readOnly) {
        PluginToolInfo info = new PluginToolInfo("plugin_demo_" + toolName, "demo", "演示插件",
                toolName, "插件工具", Map.of(), List.of(), readOnly);
        return new AgentXPluginToolCatalog.PluginAgentXTool(
                AgentXToolContext.capture("s1", "t1"), mock(PluginToolExecutor.class), info);
    }
}