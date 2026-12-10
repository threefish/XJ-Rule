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

package cn.xjbpm.rule.common.utils.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 出站 HTTP 客户端的跳转与内网策略
 */
class RestTemplateFactoryTest {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        SsrfValidator.configure(false, List.of());
    }

    @Test
    void doesNotFollowRedirects() {
        SsrfValidator.configure(true, List.of());
        AtomicInteger targetHits = new AtomicInteger();
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", baseUrl + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            targetHits.incrementAndGet();
            byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        RestTemplate restTemplate = RestTemplateFactory.getRestTemplate(new TimeoutOptions(2101, 2101));
        ResponseEntity<String> response = restTemplate.exchange(baseUrl + "/redirect", HttpMethod.GET, null, String.class);

        assertThat(response.getStatusCode().value()).isEqualTo(302);
        assertThat(targetHits).hasValue(0);
    }

    @Test
    void rejectsInternalTargetBeforeConnecting() {
        SsrfValidator.configure(false, List.of());
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/x", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });

        RestTemplate restTemplate = RestTemplateFactory.getRestTemplate(new TimeoutOptions(2102, 2102));

        assertThatThrownBy(() -> restTemplate.exchange(baseUrl + "/x", HttpMethod.GET, null, String.class))
                .isInstanceOf(SecurityException.class);
        assertThat(hits).hasValue(0);
    }
}
