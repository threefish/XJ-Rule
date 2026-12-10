/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.enums.DbType;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 数据源 JDBC URL 加固。
 * <p>
 * 保存时只做校验：协议固定为 MySQL、URL 不得携带密码、危险参数不能显式置为不安全值。
 * 建池/测试时再强制合并安全参数，保证历史数据与新数据走同一套约束。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class DbJdbcUrls {

    private static final String MYSQL_PREFIX = "jdbc:mysql://";

    /**
     * 建连时强制覆盖的参数：顺序即最终 URL 中的追加顺序
     */
    private static final Map<String, String> FORCED_PARAMS = new LinkedHashMap<>();

    static {
        FORCED_PARAMS.put("allowMultiQueries", "false");
        FORCED_PARAMS.put("autoDeserialize", "false");
        FORCED_PARAMS.put("allowLoadLocalInfile", "false");
        FORCED_PARAMS.put("allowUrlInLocalInfile", "false");
        FORCED_PARAMS.put("useInformationSchema", "true");
    }

    private DbJdbcUrls() {
    }

    /**
     * 保存前校验：不修改 URL，只拒绝明确不安全的写法
     */
    public static String validateForSave(String rawUrl, DbType type) {
        String url = requireMysqlUrl(rawUrl, type);
        rejectPasswordInUrl(url);
        for (Map.Entry<String, String> entry : parseParams(url).entrySet()) {
            String safe = forcedValue(entry.getKey());
            if (safe != null && !safe.equalsIgnoreCase(entry.getValue() == null ? "" : entry.getValue().trim())) {
                throw new IllegalArgumentException("JDBC URL 参数 " + entry.getKey() + " 只能为 " + safe);
            }
        }
        return url;
    }

    /**
     * 建连前加固：去掉危险参数的已有值，追加安全值
     */
    public static String forConnection(String rawUrl, DbType type) {
        String url = requireMysqlUrl(rawUrl, type);
        rejectPasswordInUrl(url);
        int queryIndex = url.indexOf('?');
        String base = queryIndex < 0 ? url : url.substring(0, queryIndex);
        Map<String, String> params = parseParams(url);
        params.entrySet().removeIf(entry -> forcedValue(entry.getKey()) != null);
        StringBuilder builder = new StringBuilder(base);
        char separator = '?';
        for (Map.Entry<String, String> entry : params.entrySet()) {
            builder.append(separator).append(entry.getKey()).append('=').append(entry.getValue() == null ? "" : entry.getValue());
            separator = '&';
        }
        for (Map.Entry<String, String> entry : FORCED_PARAMS.entrySet()) {
            builder.append(separator).append(entry.getKey()).append('=').append(entry.getValue());
            separator = '&';
        }
        return builder.toString();
    }

    /**
     * 列表展示用目标：host:port/db，不暴露完整 URL
     */
    public static String target(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String url = rawUrl.trim();
        if (url.toLowerCase(Locale.ROOT).startsWith(MYSQL_PREFIX)) {
            url = url.substring(MYSQL_PREFIX.length());
        }
        int cut = url.length();
        int query = url.indexOf('?');
        if (query >= 0) {
            cut = query;
        }
        int fragment = url.indexOf('#');
        if (fragment >= 0 && fragment < cut) {
            cut = fragment;
        }
        return url.substring(0, cut);
    }

    private static String requireMysqlUrl(String rawUrl, DbType type) {
        if (type != DbType.MYSQL) {
            throw new IllegalArgumentException("不支持的数据库类型: " + (type == null ? "" : type.name()));
        }
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) {
            throw new IllegalArgumentException("JDBC URL 不能为空");
        }
        if (!url.toLowerCase(Locale.ROOT).startsWith(MYSQL_PREFIX)) {
            throw new IllegalArgumentException("JDBC URL 必须以 " + MYSQL_PREFIX + " 开头");
        }
        return url;
    }

    private static void rejectPasswordInUrl(String url) {
        if (url.toLowerCase(Locale.ROOT).contains("password=")) {
            throw new IllegalArgumentException("JDBC URL 不能包含 password 参数，请填写到密码字段");
        }
    }

    /**
     * 解析查询参数；保留原始键名，同名键保留第一个
     */
    private static Map<String, String> parseParams(String url) {
        Map<String, String> params = new LinkedHashMap<>();
        int queryIndex = url.indexOf('?');
        if (queryIndex < 0 || queryIndex == url.length() - 1) {
            return params;
        }
        String query = url.substring(queryIndex + 1);
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            params.putIfAbsent(key.trim(), value);
        }
        return params;
    }

    private static String forcedValue(String key) {
        for (Map.Entry<String, String> entry : FORCED_PARAMS.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
