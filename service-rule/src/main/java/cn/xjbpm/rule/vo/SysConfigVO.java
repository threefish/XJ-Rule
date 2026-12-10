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

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotEmpty;
import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 系统配置管理端视图。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class SysConfigVO {

    private List<Item> items = List.of();

    /**
     * 当前实例加载的快照版本；跨实例最多 30 秒收敛
     */
    private long snapshotVersion;

    private long snapshotAgeMs;

    /**
     * 启动时数据库不可用、仅使用默认值时为 true
     */
    private boolean degraded;

    private int invalidCount;

    @Data
    @Builder
    public static class Item {

        private String key;

        private String group;

        private String displayName;

        private String description;

        private String type;

        /**
         * 数据库中的原始覆盖值；为空表示未覆盖，页面用默认值
         */
        private String rawValue;

        private String effectiveValue;

        private String defaultValue;

        private BigDecimal min;

        private BigDecimal max;

        private List<String> enumValues;

        private boolean editable;

        private boolean restartRequired;

        private boolean invalid;

        private String error;

        private String updatedBy;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime updatedAt;

        private int sortOrder;
    }

    /**
     * 下拉候选项；由后端按当前数据库状态现算，前端只负责渲染
     */
    public record Option(String label, String value) {
    }

    @Data
    public static class SaveRequest {

        @NotEmpty(message = "配置项不能为空")
        private List<SaveItem> items;
    }

    @Data
    public static class SaveItem {

        private String key;

        /**
         * 为空表示恢复默认值
         */
        private String value;
    }
}
