/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.properties.ExecutionProperties;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 外部触发节点白名单策略回归测试
 */
class ExecutionPolicyServiceTest {

    private RuleFlowRepository ruleFlowRepository;
    private ExecutionProperties properties;
    private ExecutionPolicyService service;

    @BeforeEach
    void setUp() {
        ruleFlowRepository = mock(RuleFlowRepository.class);
        properties = new ExecutionProperties();
        service = new ExecutionPolicyService(ruleFlowRepository, properties);
    }

    @Test
    void rejectsShellNodeByDefault() {
        when(ruleFlowRepository.findByKey("flow-shell"))
                .thenReturn(Optional.of(flow("flow-shell", "{\"nodes\":[{\"type\":\"ShellNode\"}]}")));

        SecurityException error = assertThrows(SecurityException.class,
                () -> service.assertAllowed("flow-shell", ExecutionPolicyService.TriggerSource.DYNAMIC_URL));

        assertTrue(error.getMessage().contains("ShellNode"));
    }

    @Test
    void rejectsUnsafeNodesByDefault() {
        for (String type : ExecutionProperties.UNSAFE_NODE_TYPES) {
            SecurityException error = assertThrows(SecurityException.class,
                    () -> service.assertAllowed("flow-" + type, "{\"nodes\":[{\"type\":\"" + type + "\"}]}",
                            ExecutionPolicyService.TriggerSource.OPENAPI),
                    type + " 必须被拒绝");
            assertTrue(error.getMessage().contains(type));
        }
        verify(ruleFlowRepository, never()).findByKey("flow-ShellNode");
    }

    @Test
    void rejectsUnknownNodeTypeSoNewCapabilitiesStayClosed() {
        SecurityException error = assertThrows(SecurityException.class,
                () -> service.assertAllowed("flow-future",
                        "{\"nodes\":[{\"type\":\"FutureCapabilityNode\"}]}",
                        ExecutionPolicyService.TriggerSource.MCP));

        assertTrue(error.getMessage().contains("FutureCapabilityNode"));
    }

    @Test
    void nodeWithoutTypeIsRejected() {
        assertThrows(SecurityException.class, () -> service.assertAllowed("flow-broken-node",
                "{\"nodes\":[{\"id\":\"1\"}]}", ExecutionPolicyService.TriggerSource.MCP));
    }

    @Test
    void emptyAllowlistDeniesEverything() {
        properties.setAllowedNodeTypes(Set.of());

        assertThrows(SecurityException.class, () -> service.assertAllowed("safe-flow",
                "{\"nodes\":[{\"type\":\"StartNode\"}]}", ExecutionPolicyService.TriggerSource.OPENAPI));
    }

    @Test
    void allowsFlowWithinDefaultAllowlist() {
        String content = "{\"nodes\":[{\"type\":\"StartNode\"},{\"type\":\"HttpNode\"},{\"type\":\"EndNode\"}]}";
        assertDoesNotThrow(() -> service.assertAllowed("safe-flow", content,
                ExecutionPolicyService.TriggerSource.MCP));
    }

    @Test
    void allowlistModeOnlyPermitsListedFlow() {
        properties.setNodeAccess(ExecutionProperties.NodeAccessMode.ALLOWLIST);
        properties.setAllowlist(Set.of("trusted-flow"));

        assertDoesNotThrow(() -> service.assertAllowed("trusted-flow",
                "{\"nodes\":[{\"type\":\"ShellNode\"}]}", ExecutionPolicyService.TriggerSource.OPENAPI));
        assertThrows(SecurityException.class, () -> service.assertAllowed("other-flow",
                "{\"nodes\":[{\"type\":\"ShellNode\"}]}", ExecutionPolicyService.TriggerSource.OPENAPI));
    }

    @Test
    void unrestrictedModeDisablesCheck() {
        properties.setNodeAccess(ExecutionProperties.NodeAccessMode.UNRESTRICTED);

        assertDoesNotThrow(() -> service.assertAllowed("flow-shell",
                "{\"nodes\":[{\"type\":\"ShellNode\"}]}", ExecutionPolicyService.TriggerSource.MCP));
        verify(ruleFlowRepository, never()).findByKey("flow-shell");
    }

    @Test
    void unparseableDefinitionIsRejected() {
        assertThrows(SecurityException.class, () -> service.assertAllowed("broken-flow", "not-a-json",
                ExecutionPolicyService.TriggerSource.DYNAMIC_URL));
    }

    private RuleFlowEntity flow(String key, String content) {
        RuleFlowEntity entity = new RuleFlowEntity();
        entity.setKey(key);
        entity.setContent(content);
        return entity;
    }
}
