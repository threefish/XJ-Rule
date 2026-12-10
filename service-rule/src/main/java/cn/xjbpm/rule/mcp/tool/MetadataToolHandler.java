/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.common.utils.ClassScanner;
import cn.xjbpm.rule.engine.aviator.AviatorExecutor;
import cn.xjbpm.rule.engine.aviator.annotation.FunctionDoc;
import cn.xjbpm.rule.engine.aviator.annotation.FunctionNamespace;
import cn.xjbpm.rule.engine.aviator.function.AbstractBaseFunction;
import cn.xjbpm.rule.engine.aviator.function.AviatorExtendFunction;
import cn.xjbpm.rule.engine.definition.model.enums.NodeType;
import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 元数据 Tool 处理器
 * <p>
 * 提供节点类型列表、Aviator 函数文档查询等辅助工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
public class MetadataToolHandler {

    /**
     * 列出所有节点类型
     */
    public McpSchema.CallToolResult listNodeTypes(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            var nodeTypes = Arrays.stream(NodeType.values())
                    .map(nt -> Map.of(
                            "name", nt.name(),
                            "nodeClass", nt.getNodeClass().getSimpleName(),
                            "behaviorClass", nt.getBehaviorClass().getSimpleName()
                    ))
                    .collect(Collectors.toList());
            return McpResponseConverter.success(nodeTypes);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    /**
     * 列出所有 Aviator 自定义函数文档
     */
    public McpSchema.CallToolResult listAviatorFunctions(McpSyncServerExchange exchange, Map<String, Object> args) {
        try {
            ClassScanner classScanner = new ClassScanner(AviatorExecutor.class.getPackage().getName());
            Set<Class<?>> scans = classScanner.scan();

            List<Map<String, String>> functions = new ArrayList<>();

            // 扫描 AbstractBaseFunction 子类
            scans.stream()
                    .filter(clazz -> AbstractBaseFunction.class.isAssignableFrom(clazz))
                    .filter(clazz -> !Modifier.isAbstract(clazz.getModifiers()))
                    .filter(clazz -> !Modifier.isInterface(clazz.getModifiers()))
                    .forEach(clazz -> {
                        try {
                            AbstractBaseFunction aviatorFunction =
                                    (AbstractBaseFunction) clazz.getDeclaredConstructor().newInstance();
                            for (AviatorExtendFunction doc : aviatorFunction.docs()) {
                                functions.add(Map.of(
                                        "name", doc.getLabel(),
                                        "description", doc.getDescription() != null ? doc.getDescription() : "",
                                        "example", doc.getExample() != null ? doc.getExample() : ""
                                ));
                            }
                        } catch (Exception e) {
                            log.warn("扫描 Aviator 函数失败: {}", clazz.getName(), e);
                        }
                    });

            // 扫描 @FunctionNamespace 注解类
            scans.stream()
                    .filter(clazz -> clazz.isAnnotationPresent(FunctionNamespace.class))
                    .forEach(clazz -> {
                        FunctionNamespace ns = clazz.getAnnotation(FunctionNamespace.class);
                        for (Method method : clazz.getMethods()) {
                            if (method.isAnnotationPresent(FunctionDoc.class)) {
                                FunctionDoc doc = method.getAnnotation(FunctionDoc.class);
                                String funcName = ns.name() + "." + method.getName();
                                functions.add(Map.of(
                                        "name", funcName,
                                        "description", doc.description() != null ? doc.description() : funcName,
                                        "example", doc.example() != null ? doc.example() : ""
                                ));
                            }
                        }
                    });

            return McpResponseConverter.success(functions);
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }
}
