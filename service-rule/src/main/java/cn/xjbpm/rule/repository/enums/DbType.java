/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository.enums;

import lombok.Getter;

import java.util.Locale;

/**
 * 数据源数据库类型。
 * <p>
 * 只保留项目已带驱动的 MySQL：驱动类与 URL 模板由服务端下发，前端不手填驱动。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Getter
public enum DbType {

    MYSQL("MySQL",
            "com.mysql.cj.jdbc.Driver",
            "jdbc:mysql://127.0.0.1:3306/db?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true");

    private final String label;

    private final String driverClass;

    private final String urlTemplate;

    DbType(String label, String driverClass, String urlTemplate) {
        this.label = label;
        this.driverClass = driverClass;
        this.urlTemplate = urlTemplate;
    }

    public static DbType parse(String code) {
        if (code == null || code.isBlank()) {
            return MYSQL;
        }
        try {
            return valueOf(code.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不支持的数据库类型: " + code);
        }
    }
}
