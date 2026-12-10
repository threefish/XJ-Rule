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

package cn.xjbpm.rule.common.utils;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 日志脱敏工具：请求头、URL 与自由文本中的凭据统一掩码后再进日志。
 * <p>
 * 覆盖 Authorization/Cookie/API Key、URL 内嵌账号密码、查询串里的 token/访问码，
 * 以及 JSON/文本中的 password、secret 等键值。只做字符串级替换，不解析 JSON，
 * 避免在异常路径上再次抛错。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class LogMaskUtils {

    public static final String MASK = "******";

    private static final Set<String> SENSITIVE_HEADER_NAMES = Set.of(
            "authorization", "proxy-authorization", "cookie", "set-cookie",
            "x-api-key", "api-key", "apikey", "x-auth-token", "x-access-token");

    private static final String[] SENSITIVE_HEADER_KEYWORDS = {
            "authorization", "cookie", "token", "secret", "api-key", "apikey", "password"};

    /**
     * scheme://user:pass@host 中的账号密码整段掩码
     */
    private static final Pattern URI_USERINFO =
            Pattern.compile("(\\b[a-zA-Z][a-zA-Z0-9+.-]*://)([^/\\s:@]+:[^/\\s]*)@");

    /**
     * Authorization: Bearer xxx / Basic xxx 整段掩码（含认证方案后的值）
     */
    private static final Pattern AUTH_HEADER =
            Pattern.compile("(?i)((?:proxy-)?authorization\\s*[:=]\\s*)(?:bearer|basic|digest|token)?\\s*[^\\s,;\"'}]+");

    /**
     * URL 查询串中的敏感参数值
     */
    private static final Pattern SENSITIVE_QUERY = Pattern.compile(
            "(?i)([?&](?:access_token|refresh_token|token|api_key|apikey|key|secret|password|"
                    + "access[-_]?code|signature|sig|code)=)[^&#]*");

    /**
     * 文本中的 key=value / "key":"value" 形式凭据
     */
    private static final Pattern SENSITIVE_PAIR = Pattern.compile(
            "(?i)((?:x-api-key|api[-_]?key|apikey|access[-_]?token|refresh[-_]?token|auth[-_]?token|"
                    + "token|password|passwd|secret|client[-_]?secret|access[-_]?code|cookie|set-cookie)"
                    + "\\s*[\"']?\\s*[:=]\\s*[\"']?)(?:bearer\\s+)?[^\\s,;&}\"']+");

    private LogMaskUtils() {
    }

    /**
     * 掩码请求头，输出 {@code {name=value}} 形式，敏感头只留名称
     */
    public static String maskHeaders(Map<String, ? extends Collection<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder("{");
        headers.forEach((name, values) -> {
            if (sb.length() > 1) {
                sb.append(", ");
            }
            sb.append(name).append('=');
            if (isSensitiveHeader(name)) {
                sb.append(MASK);
            } else {
                sb.append(values == null ? "[]" : values);
            }
        });
        return sb.append('}').toString();
    }

    /**
     * 掩码 URL 中的账号密码与敏感查询参数
     */
    public static String maskUrl(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String masked = URI_USERINFO.matcher(url).replaceAll("$1" + MASK + "@");
        return SENSITIVE_QUERY.matcher(masked).replaceAll("$1" + MASK);
    }

    /**
     * 掩码自由文本中的凭据；null 原样返回
     */
    public static String maskText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = URI_USERINFO.matcher(text).replaceAll("$1" + MASK + "@");
        masked = AUTH_HEADER.matcher(masked).replaceAll("$1" + MASK);
        masked = SENSITIVE_QUERY.matcher(masked).replaceAll("$1" + MASK);
        return SENSITIVE_PAIR.matcher(masked).replaceAll("$1" + MASK);
    }

    /**
     * 先脱敏再截断，用于工具入参、响应体等可能很长的内容
     */
    public static String maskAndAbbreviate(String text, int max) {
        if (text == null) {
            return null;
        }
        String masked = maskText(text);
        return masked.length() > max ? masked.substring(0, max) + "...(共" + masked.length() + "字符,已截断)" : masked;
    }

    private static boolean isSensitiveHeader(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase();
        if (SENSITIVE_HEADER_NAMES.contains(lower)) {
            return true;
        }
        for (String keyword : SENSITIVE_HEADER_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
