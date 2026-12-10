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

package cn.xjbpm.rule.mcp.tool;

import cn.xjbpm.rule.mcp.converter.McpResponseConverter;
import cn.xjbpm.rule.constant.TimeFormats;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 当前日期时间工具处理器
 * <p>
 * 为大模型提供服务器当前时间，避免依赖训练数据中的过时日期。
 * 支持通过 IANA 时区标识（如 Asia/Shanghai）或 UTC/GMT±N 指定时区。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class DateTimeToolHandler {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = TimeFormats.DATE_TIME_FORMATTER;
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter ISO_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX");
    private static final DateTimeFormatter OFFSET_FORMATTER = DateTimeFormatter.ofPattern("XXX");

    public McpSchema.CallToolResult getCurrentTime(McpSyncServerExchange exchange, Map<String, Object> args) {
        String timezone = McpResponseConverter.getStringParam(args, "timezone");
        try {
            ZoneId zone = resolveZone(timezone);
            Map<String, Object> result = buildTimeResult(ZonedDateTime.now(zone).withNano(0));
            log.debug("get_current_time: timezone={}, dateTime={}", result.get("timezone"), result.get("dateTime"));
            return McpResponseConverter.success(result);
        } catch (IllegalArgumentException e) {
            return McpResponseConverter.error(e.getMessage());
        } catch (Exception e) {
            return McpResponseConverter.error(e);
        }
    }

    static Map<String, Object> buildTimeResult(ZonedDateTime now) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dateTime", now.format(DATE_TIME_FORMATTER));
        result.put("date", now.format(DATE_FORMATTER));
        result.put("time", now.format(TIME_FORMATTER));
        result.put("iso8601", now.format(ISO_FORMATTER));
        result.put("weekday", now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.SIMPLIFIED_CHINESE));
        result.put("timezone", now.getZone().getId());
        result.put("offset", now.format(OFFSET_FORMATTER));
        result.put("epochSeconds", now.toEpochSecond());
        result.put("epochMillis", now.toInstant().toEpochMilli());
        return result;
    }

    static ZoneId resolveZone(String raw) {
        if (raw == null || raw.isBlank()) {
            return ZoneId.systemDefault();
        }
        String value = raw.trim();
        String lower = value.toLowerCase(Locale.ROOT);
        if ("local".equals(lower) || "system".equals(lower) || "default".equals(lower)
                || "本地".equals(value) || "系统".equals(value)) {
            return ZoneId.systemDefault();
        }
        if ("北京时间".equals(value) || "中国标准时间".equals(value)) {
            return ZoneId.of(TimeFormats.ZONE_ASIA_SHANGHAI);
        }
        String normalized = value;
        String upper = value.toUpperCase(Locale.ROOT);
        if (value.length() > 3 && (upper.startsWith("UTC") || upper.startsWith("GMT"))) {
            String suffix = value.substring(3).trim();
            if (suffix.startsWith("+") || suffix.startsWith("-")) {
                normalized = suffix;
            }
        }
        try {
            return ZoneId.of(normalized);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("无效的时区: " + raw
                    + "，请使用 IANA 时区标识（如 Asia/Shanghai、America/New_York）或 UTC/GMT+8 格式");
        }
    }
}
