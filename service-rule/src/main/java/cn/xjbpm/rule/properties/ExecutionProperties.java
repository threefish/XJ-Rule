/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.properties;

import cn.xjbpm.rule.engine.definition.model.enums.NodeType;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 执行安全策略配置。
 * <p>
 * 只约束“外部触发”的规则流（动态 URL / OpenAPI / MCP）；手工执行、自动化与内部调用不受影响。
 * <p>
 * 采用正向节点白名单：只有 {@link #allowedNodeTypes} 中的节点类型允许被外部触发。
 * 引擎新增节点类型时默认不在白名单内（默认拒绝），需要显式放行，避免新能力一上线就对外暴露。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.execution")
public class ExecutionProperties {

    /**
     * 外部触发默认不允许的可执行节点
     */
    public static final Set<String> UNSAFE_NODE_TYPES = Set.of(
            "ShellNode", "MavenNode", "GitNode", "SshNode", "FunctionNode");

    /**
     * 节点策略：
     * <ul>
     *     <li>RESTRICTED：外部触发只允许 {@link #allowedNodeTypes} 中的节点（默认）</li>
     *     <li>ALLOWLIST：在上面的基础上，{@link #allowlist} 中的流程可绕过节点限制</li>
     *     <li>UNRESTRICTED：不限制（仅限完全可信的部署）</li>
     * </ul>
     */
    private NodeAccessMode nodeAccess = NodeAccessMode.RESTRICTED;

    /**
     * 外部触发允许的节点类型；不在其中的节点（含未来新增类型）一律拒绝
     */
    private Set<String> allowedNodeTypes = defaultAllowedNodeTypes();

    /**
     * ALLOWLIST 模式下允许绕过节点限制的规则流 key
     */
    private Set<String> allowlist = new LinkedHashSet<>();

    public enum NodeAccessMode {
        RESTRICTED, ALLOWLIST, UNRESTRICTED
    }

    /**
     * 除可执行节点外的全部节点类型，作为默认白名单
     */
    public static Set<String> defaultAllowedNodeTypes() {
        Set<String> allowed = new LinkedHashSet<>();
        for (NodeType type : NodeType.values()) {
            if (!UNSAFE_NODE_TYPES.contains(type.name())) {
                allowed.add(type.name());
            }
        }
        return allowed;
    }
}
