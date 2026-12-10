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

package cn.xjbpm.rule.service.tool;

import cn.xjbpm.rule.service.SessionContext;
import cn.xjbpm.rule.service.UserContext;
import cn.xjbpm.rule.service.llm.LlmBillingContext;
import cn.xjbpm.rule.service.llm.LlmBillingSubject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ToolExecutionContextTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ToolExecutionContextTest {

    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @AfterEach
    void tearDown() throws InterruptedException {
        worker.shutdownNow();
        worker.awaitTermination(2, TimeUnit.SECONDS);
        clearAll();
    }

    @Test
    void injectsAllContextsIntoWorkerThread() throws Exception {
        ToolExecutionContext.Snapshot snapshot = snapshotWithUser("alice");

        String observed = worker.submit(() -> ToolExecutionContext.callWith(snapshot, "query_db", () -> String.join("|",
                String.valueOf(UserContext.getUsername()),
                UserContext.stamp(),
                String.valueOf(SessionContext.getSessionId()),
                LlmBillingContext.current() != null ? LlmBillingContext.current().userId() : "null",
                String.valueOf(MDC.get("traceId"))))).get();

        assertThat(observed).isEqualTo("alice|alice|sess-1|alice|trace-1");
    }

    @Test
    void rejectsWhenUserContextMissing() {
        ToolExecutionContext.Snapshot snapshot = new ToolExecutionContext.Snapshot("sess-1", null, null, null);
        AtomicBoolean invoked = new AtomicBoolean();

        assertThatThrownBy(() -> worker.submit(() -> ToolExecutionContext.callWith(snapshot, "query_db", () -> {
            invoked.set(true);
            return "ok";
        })).get())
                .hasCauseInstanceOf(ToolExecutionContext.MissingUserContextException.class)
                .hasMessageContaining(ToolExecutionContext.MISSING_USER_MESSAGE);
        assertThat(invoked).isFalse();
    }

    @Test
    void clearsContextAfterExecutionOnReusedThread() throws Exception {
        ToolExecutionContext.Snapshot snapshot = snapshotWithUser("alice");

        boolean cleaned = worker.submit(() -> {
            ToolExecutionContext.callWith(snapshot, "query_db", () -> "ok");
            return UserContext.current() == null
                    && SessionContext.getSessionId() == null
                    && LlmBillingContext.current() == null
                    && MDC.get("traceId") == null;
        }).get();

        assertThat(cleaned).isTrue();
    }

    @Test
    void toleratesNullBillingAndMdc() throws Exception {
        UserContext.CurrentUser user = new UserContext.CurrentUser("bob", "user", false);
        ToolExecutionContext.Snapshot snapshot = new ToolExecutionContext.Snapshot("sess-2", user, null, null);

        String result = worker.submit(() ->
                ToolExecutionContext.callWith(snapshot, "get_current_time", () -> "ok")).get();

        assertThat(result).isEqualTo("ok");
    }

    private static ToolExecutionContext.Snapshot snapshotWithUser(String username) {
        UserContext.setCurrent(new UserContext.CurrentUser(username, "user", false));
        LlmBillingContext.set(LlmBillingSubject.chat("sess-1"));
        MDC.put("traceId", "trace-1");
        ToolExecutionContext.Snapshot snapshot = ToolExecutionContext.capture("sess-1");
        clearAll();
        return snapshot;
    }

    private static void clearAll() {
        UserContext.clear();
        SessionContext.clear();
        LlmBillingContext.clear();
        MDC.clear();
    }
}
