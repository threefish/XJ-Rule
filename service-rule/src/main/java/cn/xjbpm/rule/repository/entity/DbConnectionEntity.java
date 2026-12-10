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

import cn.xjbpm.rule.converter.EncryptedStringConverter;
import cn.xjbpm.rule.repository.enums.DbType;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * AI 直连数据源配置。
 * <p>
 * 与规则流 DB 节点使用的 {@code rule_flow_credentials} 分开存放：这里带操作权限开关、
 * 行数与超时上限，且不应出现在流程凭据下拉中。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_db_connection", uniqueConstraints = {
        @UniqueConstraint(name = "uk_db_connection_name", columnNames = {"name"})
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class DbConnectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 连接名，AI 通过该名称指定连接，全局唯一
     */
    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "db_type", nullable = false, length = 20)
    private DbType dbType;

    @Column(name = "jdbc_url", nullable = false, length = 1000)
    private String jdbcUrl;

    @Column(name = "username", length = 200)
    private String username;

    @Column(name = "password", length = 500)
    @Convert(converter = EncryptedStringConverter.class)
    private String password;

    /**
     * 允许 SELECT / EXPLAIN / 表结构浏览
     */
    @Column(name = "allow_read", nullable = false)
    private Boolean allowRead = true;

    /**
     * 允许 INSERT / UPDATE / DELETE / REPLACE
     */
    @Column(name = "allow_write", nullable = false)
    private Boolean allowWrite = false;

    /**
     * 允许 CREATE / ALTER / DROP / TRUNCATE / RENAME
     */
    @Column(name = "allow_ddl", nullable = false)
    private Boolean allowDdl = false;

    /**
     * 普通用户可调用；关闭后仅管理员可访问
     */
    @Column(name = "allow_user_access", nullable = false)
    private Boolean allowUserAccess = true;

    @Column(name = "max_rows", nullable = false)
    private Integer maxRows = 100;

    @Column(name = "query_timeout_seconds", nullable = false)
    private Integer queryTimeoutSeconds = 30;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    @Column(name = "remark", length = 255)
    private String remark;

    @Column(name = "create_time", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
