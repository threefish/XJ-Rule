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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.properties.ExecutionProperties;
import cn.xjbpm.rule.repository.RuleFlowRepository;
import cn.xjbpm.rule.repository.entity.RuleFlowEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外部触发执行策略。
 * <p>
 * 动态 URL / OpenAPI / MCP 等外部入口在启动流程前必须经过本服务：规则流中的每个节点类型
 * 都必须在 {@code rule.execution.allowed-node-types} 白名单内。正向白名单让“新增节点类型”
 * 默认不可外部触发，而不是像黑名单那样默认放开。
 * <p>
 * 手工执行、自动化、触发器等内部入口不走此策略。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExecutionPolicyService {

    private final RuleFlowRepository ruleFlowRepository;
    private final ExecutionProperties executionProperties;

    public void assertAllowed(String flowKey, TriggerSource source) {
        assertAllowed(flowKey, null, source);
    }

    /**
     * @param flowKey         规则流 key
     * @param contentOverride 调用方自带的内容（如重试），为空时从库中读取已部署内容
     * @param source          触发来源，仅用于日志与错误提示
     */
    public void assertAllowed(String flowKey, String contentOverride, TriggerSource source) {
        ExecutionProperties.NodeAccessMode mode = executionProperties.getNodeAccess();
        if (mode == ExecutionProperties.NodeAccessMode.UNRESTRICTED) {
            return;
        }
        if (mode == ExecutionProperties.NodeAccessMode.ALLOWLIST
                && executionProperties.getAllowlist() != null
                && executionProperties.getAllowlist().contains(flowKey)) {
            return;
        }

        String content = contentOverride;
        if (!StringUtils.hasText(content)) {
            content = ruleFlowRepository.findByKey(flowKey)
                    .map(RuleFlowEntity::getContent)
                    .orElse(null);
        }
        if (!StringUtils.hasText(content)) {
            // 流程不存在时交给引擎报错，不在策略层伪造结果
            return;
        }

        Set<String> denied = findDisallowedNodes(content);
        if (!denied.isEmpty()) {
            log.warn("拒绝外部触发未授权节点的规则流: source={}, flowKey={}, nodes={}", source, flowKey, denied);
            throw new SecurityException(String.format(
                    "规则流 %s 包含外部触发未授权的节点 %s，当前策略禁止通过 %s 触发",
                    flowKey, String.join(",", denied), source));
        }
    }

    private Set<String> findDisallowedNodes(String content) {
        Set<String> allowed = executionProperties.getAllowedNodeTypes();
        if (allowed == null) {
            allowed = Set.of();
        }
        try {
            Map<String, Object> root = JsonUtils.json2Obj(content, Map.class);
            Object nodes = root == null ? null : root.get("nodes");
            if (!(nodes instanceof List<?> nodeList)) {
                // 结构不符合预期时无法证明安全，按拒绝处理
                throw new IllegalStateException("缺少 nodes 节点列表");
            }
            Set<String> denied = new LinkedHashSet<>();
            for (Object item : nodeList) {
                if (!(item instanceof Map<?, ?> node)) {
                    throw new IllegalStateException("节点定义格式非法");
                }
                Object rawType = node.get("type");
                if (!(rawType instanceof String type) || !StringUtils.hasText(type)) {
                    // 没有 type 无法判定能力，按拒绝处理
                    throw new IllegalStateException("节点缺少 type");
                }
                if (!allowed.contains(type)) {
                    denied.add(type);
                }
            }
            return denied;
        } catch (Exception e) {
            // 无法解析就无法证明安全，按拒绝处理
            log.warn("规则流定义解析失败，按拒绝处理: {}", e.getMessage());
            throw new SecurityException("规则流定义无法解析，已拒绝外部触发");
        }
    }

    public enum TriggerSource {
        DYNAMIC_URL, OPENAPI, MCP
    }
}
