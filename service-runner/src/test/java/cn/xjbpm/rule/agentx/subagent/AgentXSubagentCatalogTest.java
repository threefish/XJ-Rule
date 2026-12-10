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
package cn.xjbpm.rule.agentx.subagent;

import cn.xjbpm.rule.agentx.config.AgentXProperties;
import cn.xjbpm.rule.agentx.kernel.AgentXToolkitFactory;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionMode;
import cn.xjbpm.rule.agentx.permission.AgentXPermissionPolicy;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 声明映射：工具白名单取交集、只读过滤依赖 allowWrite 与 FULL（产出工具例外）、
 * 排除委派/交互/计划工具、空工具集跳过、general-purpose 永远追加拦截声明。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXSubagentCatalogTest {

    private AgentXProperties properties;
    private SubagentDefinitionRepository repository;
    private Toolkit toolkit;

    @BeforeEach
    void setUp() {
        properties = new AgentXProperties();
        repository = mock(SubagentDefinitionRepository.class);
        toolkit = new Toolkit();
        register("read_a", true);
        register("read_b", true);
        register("write_a", false);
        register("write_file", false);
        register("ask_user_question", false);
        register("plan_write", false);
        register("agent_spawn", false);
    }

    @Test
    void enabledDefinitionMapsToSubagentDeclaration() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer", "read_a,write_a", true, 50)));

        AgentXSubagentCatalog.Result result = catalog().declarations(bundle(), full());

        assertTrue(result.hasSpawnable());
        assertEquals(2, result.declarations().size());
        SubagentDeclaration declaration = result.declarations().get(0);
        assertEquals("explorer", declaration.getName());
        assertEquals(List.of("read_a", "write_a"), declaration.getTools());
        assertEquals(SubagentDeclaration.Mode.SUBAGENT, declaration.getMode());
        assertEquals(20, declaration.getSteps(), "轮次上限 20");
        assertTrue(declaration.isInheritParentPermissions());
        assertFalse(Boolean.TRUE.equals(declaration.getExposeToUser()));
        assertFalse(declaration.isHidden());
    }

    @Test
    void maxTurnsDefaultsAndClampsToRange() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("a", "read_a", false, null),
                        entity("b", "read_a", false, 0),
                        entity("c", "read_a", false, 5)));

        List<SubagentDeclaration> declarations = catalog().declarations(bundle(), full()).declarations();

        assertEquals(8, declarations.get(0).getSteps());
        assertEquals(1, declarations.get(1).getSteps());
        assertEquals(5, declarations.get(2).getSteps());
    }

    @Test
    void generalPurposeBlockerIsAlwaysAppendedAndHidden() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of());

        AgentXSubagentCatalog.Result result = catalog().declarations(bundle(), full());

        assertFalse(result.hasSpawnable());
        assertEquals(1, result.declarations().size());
        SubagentDeclaration blocker = result.declarations().get(0);
        assertEquals(SubagentDefinitionEntity.KEY_GENERAL_PURPOSE, blocker.getName());
        assertTrue(blocker.isHidden());
        assertEquals(SubagentDeclaration.Mode.PRIMARY, blocker.getMode());
    }

    @Test
    void disabledFeatureSkipsRepositoryAndRegistersOnlyBlocker() {
        properties.getSubagent().setEnabled(false);

        AgentXSubagentCatalog.Result result = catalog().declarations(bundle(), full());

        assertFalse(result.hasSpawnable());
        assertEquals(1, result.declarations().size());
        verify(repository, never()).findByEnabledTrueOrderBySortOrderAscIdAsc();
    }

    @Test
    void emptyToolScopeSkipsDefinition() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer", " , ", true, 8)));

        AgentXSubagentCatalog.Result result = catalog().declarations(bundle(), full());

        assertFalse(result.hasSpawnable());
        assertEquals(1, result.declarations().size(), "只有 general-purpose 拦截声明");
    }

    @Test
    void writeToolsRequireAllowWriteAndFullPermission() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer", "read_a,write_a", false, 8)));

        assertEquals(List.of("read_a"),
                catalog().declarations(bundle(), full()).declarations().get(0).getTools(),
                "allowWrite=false 只保留只读工具");

        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer", "read_a,write_a", true, 8)));
        assertEquals(List.of("read_a"),
                catalog().declarations(bundle(), auto()).declarations().get(0).getTools(),
                "非 FULL 权限即使 allowWrite=true 也只保留只读工具");

        assertEquals(List.of("read_a", "write_a"),
                catalog().declarations(bundle(), full()).declarations().get(0).getTools());
    }

    @Test
    void artifactToolsStayGrantedWhenAllowWriteEvenWithoutFullPermission() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("analyst", "read_a,write_a,write_file", true, 12)));

        assertEquals(List.of("read_a", "write_file"),
                catalog().declarations(bundle(), auto()).declarations().get(0).getTools(),
                "产出工具不受完全放行限制，其余写工具仍被过滤");
        assertEquals(List.of("read_a", "write_a", "write_file"),
                catalog().declarations(bundle(), full()).declarations().get(0).getTools());

        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("analyst", "read_a,write_file", false, 12)));
        assertEquals(List.of("read_a"),
                catalog().declarations(bundle(), auto()).declarations().get(0).getTools(),
                "未开启写权限时产出工具同样被过滤");
    }

    @Test
    void excludedToolsAreNeverGranted() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer",
                        "read_a,ask_user_question,plan_write,agent_spawn", true, 8)));

        assertEquals(List.of("read_a"),
                catalog().declarations(bundle(), full()).declarations().get(0).getTools(),
                "委派/交互/计划工具一律忽略");
    }

    @Test
    void unavailableToolsAreDroppedAndAllMissingSkipsDefinition() {
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(entity("explorer", "read_a,ghost_tool", false, 8),
                        entity("ghost", "ghost_tool", false, 8)));

        AgentXSubagentCatalog.Result result = catalog().declarations(bundle(), full());

        assertEquals(2, result.declarations().size(), "explorer + general-purpose");
        assertEquals("explorer", result.declarations().get(0).getName());
        assertEquals(List.of("read_a"), result.declarations().get(0).getTools());
    }

    @Test
    void blankDescriptionOrBodySkipsDefinition() {
        SubagentDefinitionEntity noBody = entity("no-body", "read_a", false, 8);
        noBody.setBody(" ");
        SubagentDefinitionEntity noDescription = entity("no-desc", "read_a", false, 8);
        noDescription.setDescription(null);
        when(repository.findByEnabledTrueOrderBySortOrderAscIdAsc())
                .thenReturn(List.of(noBody, noDescription));

        assertFalse(catalog().declarations(bundle(), full()).hasSpawnable());
    }

    private AgentXSubagentCatalog catalog() {
        return new AgentXSubagentCatalog(properties, repository);
    }

    private AgentXToolkitFactory.Bundle bundle() {
        LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        groups.put("基础工具", List.copyOf(toolkit.getToolNames()));
        return new AgentXToolkitFactory.Bundle(toolkit, groups);
    }

    private static AgentXPermissionPolicy full() {
        return new AgentXPermissionPolicy(AgentXPermissionMode.FULL, null);
    }

    private static AgentXPermissionPolicy auto() {
        return new AgentXPermissionPolicy(AgentXPermissionMode.AUTO, null);
    }

    private void register(String name, boolean readOnly) {
        AgentTool tool = mock(AgentTool.class);
        when(tool.getName()).thenReturn(name);
        when(tool.isReadOnly()).thenReturn(readOnly);
        toolkit.registerAgentTool(tool);
    }

    private static SubagentDefinitionEntity entity(String key, String toolScope, boolean allowWrite,
                                                   Integer maxTurns) {
        SubagentDefinitionEntity entity = new SubagentDefinitionEntity();
        entity.setAgentKey(key);
        entity.setName("名称-" + key);
        entity.setDescription("说明-" + key);
        entity.setBody("正文-" + key);
        entity.setToolScope(toolScope);
        entity.setAllowWrite(allowWrite);
        entity.setMaxTurns(maxTurns);
        entity.setEnabled(true);
        return entity;
    }
}
