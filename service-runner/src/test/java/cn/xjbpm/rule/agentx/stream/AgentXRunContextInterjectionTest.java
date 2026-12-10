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
package cn.xjbpm.rule.agentx.stream;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 插话队列：顺序入队、一次取尽、收尾后拒收并返回未生效 id。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class AgentXRunContextInterjectionTest {

    private AgentXRunContext context() {
        return new AgentXRunContext("s1", "t1", new AgentXTurnBuffer(1000, 1024));
    }

    @Test
    void drainReturnsQueuedInterjectionsInOrderAndOnlyOnce() {
        AgentXRunContext context = context();
        assertTrue(context.enqueueInterjection(1L, "改用英文"));
        assertTrue(context.enqueueInterjection(2L, "结尾附上摘要"));

        List<AgentXRunContext.Interjection> drained = context.drainInterjections();
        assertEquals(List.of(1L, 2L),
                drained.stream().map(AgentXRunContext.Interjection::messageId).toList());
        assertEquals("改用英文", drained.get(0).text());

        assertTrue(context.drainInterjections().isEmpty());
    }

    @Test
    void closeReturnsNeverDrainedIdsAndRejectsAfterwards() {
        AgentXRunContext context = context();
        context.enqueueInterjection(1L, "第一条");
        context.enqueueInterjection(2L, "第二条");
        context.drainInterjections();

        context.enqueueInterjection(3L, "第三条");
        assertEquals(List.of(3L), context.closeInterjections());
        assertFalse(context.enqueueInterjection(4L, "第四条"));
    }

    @Test
    void closeWithoutPendingDropsNothing() {
        AgentXRunContext context = context();
        context.enqueueInterjection(1L, "已注入");
        context.drainInterjections();

        assertTrue(context.closeInterjections().isEmpty());
    }

    @Test
    void removeTakesOnlyQueuedInterjection() {
        AgentXRunContext context = context();
        context.enqueueInterjection(1L, "第一条");
        context.enqueueInterjection(2L, "第二条");

        assertTrue(context.removeInterjection(1L));
        assertFalse(context.removeInterjection(1L));
        assertEquals(List.of(2L), context.drainInterjections().stream()
                .map(AgentXRunContext.Interjection::messageId).toList());
    }

    @Test
    void removeRejectsAlreadyInjectedOrClosedQueue() {
        AgentXRunContext context = context();
        context.enqueueInterjection(1L, "已注入");
        context.drainInterjections();

        assertFalse(context.removeInterjection(1L));
        assertTrue(context.closeInterjections().isEmpty());
    }
}
