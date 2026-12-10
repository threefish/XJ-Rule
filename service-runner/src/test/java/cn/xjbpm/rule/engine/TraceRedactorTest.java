/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.engine;

import cn.xjbpm.rule.engine.runtime.trace.TraceRedactor;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TraceRedactorTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class TraceRedactorTest {

    @Test
    void masksSensitiveHeadersAndDropsInjectedOnes() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer secret-token");
        headers.put("X-Api-Key", "abc123");
        headers.put("Accept", "application/json");
        Map<String, String> traced = TraceRedactor.header(headers, Set.of("x-api-key"));

        assertEquals(TraceRedactor.MASK, traced.get("Authorization"));
        assertEquals("application/json", traced.get("Accept"));
        assertFalse(traced.containsKey("X-Api-Key"));
    }

    @Test
    void masksSensitiveQueryParams() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("access_token", "t-1");
        params.put("page", "1");
        params.put("keyword", "hello");

        Map<String, String> traced = TraceRedactor.params(params, Set.of());

        assertEquals(TraceRedactor.MASK, traced.get("access_token"));
        assertEquals("1", traced.get("page"));
        assertEquals("hello", traced.get("keyword"));
    }

    @Test
    void masksNestedJsonBody() {
        String body = "{\"user\":{\"name\":\"alice\",\"password\":\"p@ss\"},\"items\":[{\"token\":\"t\"}],\"page\":1}";
        String redacted = TraceRedactor.body(body);

        assertFalse(redacted.contains("p@ss"));
        assertFalse(redacted.contains("\"t\""));
        assertTrue(redacted.contains("alice"));
        assertTrue(redacted.contains("\"page\":1"));
    }

    @Test
    void masksFormBody() {
        assertEquals("username=alice&password=" + TraceRedactor.MASK,
                TraceRedactor.body("username=alice&password=p@ss"));
    }

    @Test
    void hidesUnstructuredBodyContainingSecrets() {
        assertEquals(TraceRedactor.MASK, TraceRedactor.body("Bearer abc.def.ghi token=xyz"));
        assertEquals("plain text", TraceRedactor.body("plain text"));
    }
}
