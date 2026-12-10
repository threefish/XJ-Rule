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

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DateTimeToolHandlerTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DateTimeToolHandlerTest {

    private final DateTimeToolHandler handler = new DateTimeToolHandler();

    @Test
    void resolveZoneDefaultsToSystemZone() {
        assertEquals(ZoneId.systemDefault(), DateTimeToolHandler.resolveZone(null));
        assertEquals(ZoneId.systemDefault(), DateTimeToolHandler.resolveZone(""));
        assertEquals(ZoneId.systemDefault(), DateTimeToolHandler.resolveZone("  "));
        assertEquals(ZoneId.systemDefault(), DateTimeToolHandler.resolveZone("local"));
    }

    @Test
    void resolveZoneSupportsIanaAndOffsetFormats() {
        assertEquals(ZoneId.of("Asia/Shanghai"), DateTimeToolHandler.resolveZone("Asia/Shanghai"));
        assertEquals(ZoneId.of("America/New_York"), DateTimeToolHandler.resolveZone(" America/New_York "));
        assertEquals(ZoneOffset.ofHours(8), DateTimeToolHandler.resolveZone("UTC+8"));
        assertEquals(ZoneOffset.ofHours(8), DateTimeToolHandler.resolveZone("GMT+08:00"));
        assertEquals(ZoneOffset.ofHours(-5), DateTimeToolHandler.resolveZone("UTC-5"));
        assertEquals(ZoneId.of("Asia/Shanghai"), DateTimeToolHandler.resolveZone("北京时间"));
        assertEquals(ZoneId.of("UTC"), DateTimeToolHandler.resolveZone("UTC"));
    }

    @Test
    void resolveZoneRejectsInvalidInput() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> DateTimeToolHandler.resolveZone("Mars/Olympus"));
        assertTrue(e.getMessage().contains("无效的时区"));
    }

    @Test
    void buildTimeResultFormatsAllFields() {
        ZonedDateTime time = ZonedDateTime.of(2026, 10, 23, 14, 5, 9, 0, ZoneId.of("Asia/Shanghai"));

        Map<String, Object> result = DateTimeToolHandler.buildTimeResult(time);

        assertEquals("2026-10-23 14:05:09", result.get("dateTime"));
        assertEquals("2026-10-23", result.get("date"));
        assertEquals("14:05:09", result.get("time"));
        assertEquals("2026-10-23T14:05:09+08:00", result.get("iso8601"));
        assertEquals("星期五", result.get("weekday"));
        assertEquals("Asia/Shanghai", result.get("timezone"));
        assertEquals("+08:00", result.get("offset"));
        assertEquals(time.toEpochSecond(), result.get("epochSeconds"));
        assertEquals(time.toInstant().toEpochMilli(), result.get("epochMillis"));
    }

    @Test
    void getCurrentTimeReturnsRequestedTimezone() {
        McpSchema.CallToolResult result = handler.getCurrentTime(null, Map.of("timezone", "Asia/Shanghai"));

        assertFalse(Boolean.TRUE.equals(result.isError()));
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        assertTrue(text.contains("\"timezone\":\"Asia/Shanghai\""), text);
        assertTrue(text.matches("(?s).*\"dateTime\":\"\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\".*"), text);
        assertTrue(text.matches("(?s).*\"offset\":\"\\+08:00\".*"), text);
    }

    @Test
    void getCurrentTimeReturnsErrorForInvalidTimezone() {
        McpSchema.CallToolResult result = handler.getCurrentTime(null, Map.of("timezone", "Not/AZone"));

        assertTrue(Boolean.TRUE.equals(result.isError()));
        String text = ((McpSchema.TextContent) result.content().get(0)).text();
        assertTrue(text.contains("无效的时区"), text);
    }
}
