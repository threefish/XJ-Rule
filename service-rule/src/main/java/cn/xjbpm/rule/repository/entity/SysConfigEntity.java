/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 系统配置覆盖项。
 * <p>
 * 表中只保存“覆盖值”，没有行或值为空时使用代码默认值；不保存密钥类配置。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_sys_config",
        indexes = @Index(name = "idx_sys_config_group", columnList = "group_name"),
        uniqueConstraints = @UniqueConstraint(name = "uk_sys_config_key", columnNames = "config_key"))
@Data
@NoArgsConstructor
public class SysConfigEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "config_key", nullable = false, length = 128)
    private String configKey;

    /**
     * 覆盖值；为空表示恢复默认。删除采用清空值而非物理删除，
     * 否则 max(version) 轮询无法感知“最大版本那一行被删掉”的变更
     */
    @Column(name = "config_value", length = 2048)
    private String configValue;

    @Column(name = "value_type", nullable = false, length = 16)
    private String valueType;

    @Column(name = "group_name", nullable = false, length = 64)
    private String groupName;

    @Column(name = "display_name", nullable = false, length = 128)
    private String displayName;

    @Column(name = "description", length = 512)
    private String description;

    @Column(name = "min_value", precision = 20, scale = 6)
    private BigDecimal minValue;

    @Column(name = "max_value", precision = 20, scale = 6)
    private BigDecimal maxValue;

    @Column(name = "enum_values", length = 512)
    private String enumValues;

    @Column(name = "editable", nullable = false)
    private Boolean editable = true;

    @Column(name = "restart_required", nullable = false)
    private Boolean restartRequired = false;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder = 0;

    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "updated_by", length = 64)
    private String updatedBy;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
