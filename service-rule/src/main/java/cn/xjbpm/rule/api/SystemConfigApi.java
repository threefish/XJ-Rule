/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.api;

import cn.xjbpm.rule.properties.KnowledgeProperties;
import cn.xjbpm.rule.security.RequireRole;
import cn.xjbpm.rule.service.config.SysConfigKey;
import cn.xjbpm.rule.service.config.SysConfigOption;
import cn.xjbpm.rule.service.config.SysConfigRegistry;
import cn.xjbpm.rule.service.config.SysConfigService;
import cn.xjbpm.rule.service.config.SysConfigSnapshot;
import cn.xjbpm.rule.vo.SysConfigVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 系统功能状态与运行期配置管理。
 * <p>
 * 所有 GET 只读进程内快照，不查数据库；保存/重置在本实例立即生效，其他实例最多 30 秒收敛。
 */
@Slf4j
@RequireRole(RequireRole.Role.ADMIN)
@RestController
@RequestMapping("/manage/ruleflow/system")
@RequiredArgsConstructor
public class SystemConfigApi {

    private final KnowledgeProperties knowledgeProperties;

    private final SysConfigService sysConfigService;

    private final SysConfigRegistry sysConfigRegistry;

    /**
     * 查询各功能模块的启用状态
     */
    @GetMapping("/feature-status")
    public ResultVO<Map<String, Object>> featureStatus() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeEnabled", knowledgeProperties.isEnabled());
        return ResultVO.success(result);
    }

    /**
     * 配置列表；只读快照，可按 group 过滤
     */
    @GetMapping("/config")
    public ResultVO<SysConfigVO> config(@RequestParam(required = false) String group) {
        return ResultVO.success(buildView(group));
    }

    /**
     * 需要下拉渲染的配置键的候选项。
     * <p>
     * 单独成接口，避免 /config 的零数据库访问约定被破坏；选项依赖模型等业务数据，
     * 单个键查询失败只跳过该键，页面退回文本输入。
     */
    @GetMapping("/config/options")
    public ResultVO<Map<String, List<SysConfigVO.Option>>> configOptions() {
        Map<String, List<SysConfigVO.Option>> result = new LinkedHashMap<>();
        for (SysConfigKey key : sysConfigRegistry.keys()) {
            Supplier<List<SysConfigOption>> supplier = key.getOptionsSupplier();
            if (supplier == null) {
                continue;
            }
            try {
                result.put(key.getKey(), supplier.get().stream()
                        .map(option -> new SysConfigVO.Option(option.label(), option.value()))
                        .toList());
            } catch (RuntimeException e) {
                log.warn("加载配置候选值失败，前端将退回文本输入: {}", key.getKey(), e);
            }
        }
        return ResultVO.success(result);
    }

    /**
     * 批量保存；值为空表示恢复默认。整体校验通过才落库
     */
    @PutMapping("/config")
    public ResultVO<SysConfigVO> save(@Valid @RequestBody SysConfigVO.SaveRequest request) {
        Map<String, String> values = new LinkedHashMap<>();
        for (SysConfigVO.SaveItem item : request.getItems()) {
            if (item == null || !StringUtils.hasText(item.getKey())) {
                throw new IllegalArgumentException("配置键不能为空");
            }
            String key = item.getKey().trim();
            if (values.containsKey(key)) {
                throw new IllegalArgumentException("配置键重复: " + key);
            }
            values.put(key, item.getValue());
        }
        sysConfigService.save(values);
        return ResultVO.success(buildView(null));
    }

    /**
     * 恢复单项默认值
     */
    @DeleteMapping("/config/{key}")
    public ResultVO<SysConfigVO> reset(@PathVariable String key) {
        sysConfigService.reset(key);
        return ResultVO.success(buildView(null));
    }

    /**
     * 强制从数据库重建快照，排障用
     */
    @PostMapping("/config/reload")
    public ResultVO<SysConfigVO> reload() {
        sysConfigService.reload();
        return ResultVO.success(buildView(null));
    }

    private SysConfigVO buildView(String group) {
        SysConfigSnapshot snapshot = sysConfigService.snapshot();
        Map<String, Object> baseline = sysConfigService.baseline();
        List<SysConfigVO.Item> items = new ArrayList<>();
        for (SysConfigKey key : sysConfigRegistry.keys()) {
            if (StringUtils.hasText(group) && !group.equals(key.getGroup())) {
                continue;
            }
            Object effective = snapshot.effective().get(key.getKey());
            Object defaultValue = baseline.get(key.getKey());
            SysConfigSnapshot.Audit audit = snapshot.audits().get(key.getKey());
            String error = snapshot.invalid().get(key.getKey());
            items.add(SysConfigVO.Item.builder()
                    .key(key.getKey())
                    .group(key.getGroup())
                    .displayName(key.getDisplayName())
                    .description(key.getDescription())
                    .type(key.getType().name())
                    .rawValue(snapshot.raw().get(key.getKey()))
                    .effectiveValue(key.getType().format(effective))
                    .defaultValue(key.getType().format(defaultValue))
                    .min(key.getMin())
                    .max(key.getMax())
                    .enumValues(key.getEnumValues())
                    .editable(key.isEditable())
                    .restartRequired(key.isRestartRequired())
                    .invalid(error != null)
                    .error(error)
                    .updatedBy(audit == null ? null : audit.updatedBy())
                    .updatedAt(audit == null ? null : audit.updatedAt())
                    .sortOrder(key.getSortOrder())
                    .build());
        }
        // 代码升级后已废弃的键仍要能被管理员看到并清理，否则会一直静默留在库里
        if (!StringUtils.hasText(group)) {
            snapshot.invalid().forEach((key, error) -> {
                if (sysConfigRegistry.find(key) != null) {
                    return;
                }
                items.add(SysConfigVO.Item.builder()
                        .key(key)
                        .group("unknown")
                        .displayName(key)
                        .description("该配置键在当前版本中已不存在，请清理")
                        .type("-")
                        .effectiveValue(null)
                        .defaultValue(null)
                        .editable(false)
                        .invalid(true)
                        .error(error)
                        .sortOrder(Integer.MAX_VALUE)
                        .build());
            });
        }
        SysConfigVO vo = new SysConfigVO();
        vo.setItems(items);
        vo.setSnapshotVersion(snapshot.version());
        vo.setSnapshotAgeMs(Math.max(0L, Duration.between(snapshot.loadedAt(), Instant.now()).toMillis()));
        vo.setDegraded(snapshot.degraded());
        vo.setInvalidCount(snapshot.invalid().size());
        return vo;
    }
}
