/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import cn.xjbpm.rule.repository.enums.DbType;
import cn.xjbpm.rule.service.DbJdbcUrls;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * AI 直连数据源视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class DbConnectionVO {

    /**
     * 详情接口回填密码时使用的哨兵值；保存时原样返回表示保留原密码
     */
    public static final String PASSWORD_SENTINEL = "******";

    @Data
    public static class Meta {
        private List<TypeMeta> types;
        private Integer defaultMaxRows;
        private Integer maxRows;
        private Integer defaultQueryTimeoutSeconds;
        private Integer maxQueryTimeoutSeconds;
    }

    @Data
    public static class TypeMeta {
        private String code;
        private String label;
        private String driverClass;
        private String urlTemplate;

        public static TypeMeta from(DbType type) {
            TypeMeta meta = new TypeMeta();
            meta.setCode(type.name());
            meta.setLabel(type.getLabel());
            meta.setDriverClass(type.getDriverClass());
            meta.setUrlTemplate(type.getUrlTemplate());
            return meta;
        }
    }

    @Data
    public static class Save {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        private String name;

        private String dbType;

        @NotBlank
        private String jdbcUrl;

        private String username;

        private String password;

        private Boolean allowRead;

        private Boolean allowWrite;

        private Boolean allowDdl;

        private Boolean allowUserAccess;

        private Integer maxRows;

        private Integer queryTimeoutSeconds;

        private Boolean enabled;

        private String remark;
    }

    @Data
    public static class ListQuery {
        private String name;
        private String dbType;
        private Boolean enabled;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String dbType;

        private String dbTypeLabel;

        /**
         * 列表只展示 host:port/db，不返回完整 URL、账号与密码
         */
        private String target;

        private Boolean allowRead;

        private Boolean allowWrite;

        private Boolean allowDdl;

        private Boolean allowUserAccess;

        private Boolean enabled;

        private String remark;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static ListItem fromEntity(DbConnectionEntity entity) {
            if (entity == null) {
                return null;
            }
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setName(entity.getName());
            item.setDbType(entity.getDbType().name());
            item.setDbTypeLabel(entity.getDbType().getLabel());
            item.setTarget(DbJdbcUrls.target(entity.getJdbcUrl()));
            item.setAllowRead(entity.getAllowRead());
            item.setAllowWrite(entity.getAllowWrite());
            item.setAllowDdl(entity.getAllowDdl());
            item.setAllowUserAccess(entity.getAllowUserAccess());
            item.setEnabled(entity.getEnabled());
            item.setRemark(entity.getRemark());
            item.setCreateTime(entity.getCreateTime());
            item.setUpdateTime(entity.getUpdateTime());
            return item;
        }
    }

    @Data
    public static class Detail {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String name;

        private String dbType;

        private String jdbcUrl;

        private String username;

        private String password;

        private Boolean allowRead;

        private Boolean allowWrite;

        private Boolean allowDdl;

        private Boolean allowUserAccess;

        private Integer maxRows;

        private Integer queryTimeoutSeconds;

        private Boolean enabled;

        private String remark;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createTime;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updateTime;

        public static Detail fromEntity(DbConnectionEntity entity) {
            if (entity == null) {
                return null;
            }
            Detail detail = new Detail();
            detail.setId(entity.getId());
            detail.setName(entity.getName());
            detail.setDbType(entity.getDbType().name());
            detail.setJdbcUrl(entity.getJdbcUrl());
            detail.setUsername(entity.getUsername());
            detail.setPassword(entity.getPassword() == null || entity.getPassword().isBlank()
                    ? null : PASSWORD_SENTINEL);
            detail.setAllowRead(entity.getAllowRead());
            detail.setAllowWrite(entity.getAllowWrite());
            detail.setAllowDdl(entity.getAllowDdl());
            detail.setAllowUserAccess(entity.getAllowUserAccess());
            detail.setMaxRows(entity.getMaxRows());
            detail.setQueryTimeoutSeconds(entity.getQueryTimeoutSeconds());
            detail.setEnabled(entity.getEnabled());
            detail.setRemark(entity.getRemark());
            detail.setCreateTime(entity.getCreateTime());
            detail.setUpdateTime(entity.getUpdateTime());
            return detail;
        }
    }

    @Data
    public static class ToggleRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private Boolean enabled;
    }

    @Data
    public static class PermissionRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private Boolean allowRead;

        private Boolean allowWrite;

        private Boolean allowDdl;

        private Boolean allowUserAccess;
    }

    @Data
    public static class TestRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        private String dbType;

        private String jdbcUrl;

        private String username;

        private String password;
    }

    @Data
    public static class TestResult {
        private boolean success;
        private String message;
        private String productName;
        private String productVersion;
        private String catalog;
        private long elapsedMs;
    }

    public static Meta meta(DbType type, int defaultMaxRows, int maxRows,
                            int defaultQueryTimeoutSeconds, int maxQueryTimeoutSeconds) {
        Meta meta = new Meta();
        meta.setTypes(Arrays.stream(DbType.values()).map(TypeMeta::from).toList());
        meta.setDefaultMaxRows(defaultMaxRows);
        meta.setMaxRows(maxRows);
        meta.setDefaultQueryTimeoutSeconds(defaultQueryTimeoutSeconds);
        meta.setMaxQueryTimeoutSeconds(maxQueryTimeoutSeconds);
        return meta;
    }
}
