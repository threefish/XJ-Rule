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
package cn.xjbpm.rule.agentx.memory;

import cn.xjbpm.rule.RuleEngineApplication;
import cn.xjbpm.rule.agentx.AgentXException;
import cn.xjbpm.rule.repository.AgentXMemoryRepository;
import cn.xjbpm.rule.repository.entity.AgentXMemoryEntity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 记忆作用域：个人隔离、全局读写权限、注入时个人覆盖全局。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@SpringBootTest(classes = RuleEngineApplication.class, properties = {
        "rule.knowledge.enabled=false",
        "rule.plugin.worker-probe=false",
        "rule.mcp.allow-anonymous=true",
        "service.config-refresh-initial-delay-ms=3600000",
        "service.llm.usage-flush-interval-ms=60000"
})
class AgentXMemoryScopeTest {

    @Autowired
    private AgentXMemoryService memoryService;
    @Autowired
    private AgentXMemoryRepository memoryRepository;

    @Test
    void personalMemoryIsOwnerScoped() {
        String alice = uniqueUser("alice");
        String bob = uniqueUser("bob");
        String key = "pref-" + UUID.randomUUID();
        memoryService.save(alice, false, "personal", key, "喜欢表格化回答", "preference", "high");

        assertTrue(findKey(memoryService.search(alice, key, "personal", 10), key));
        assertFalse(findKey(memoryService.search(bob, key, "personal", 10), key),
                "个人记忆不能被其他用户检索到");
        assertTrue(memoryService.list(bob, "personal", key, 20).isEmpty());
    }

    @Test
    void globalMemoryWriteRequiresAdminButReadIsShared() {
        String admin = uniqueUser("admin");
        String member = uniqueUser("member");
        String key = "rule-" + UUID.randomUUID();

        AgentXException denied = assertThrows(AgentXException.class,
                () -> memoryService.save(member, false, "global", key, "全局约定测试", "fact", "medium"));
        assertEquals(AgentXException.CODE_FORBIDDEN, denied.getCode());

        memoryService.save(admin, true, "global", key, "全局约定测试", "fact", "medium");
        assertTrue(findKey(memoryService.search(member, key, "global", 10), key),
                "全局记忆所有登录用户可读");
        assertTrue(findKey(memoryService.list(member, "global", key, 20), key));
    }

    @Test
    void injectionPrefersPersonalAndShadowsGlobalSameKey() {
        String alice = uniqueUser("alice");
        String admin = uniqueUser("admin");
        String key = "tone-" + UUID.randomUUID();
        String topic = "语气-" + key.substring(key.length() - 8);
        memoryService.save(admin, true, "global", key, topic + "：全局正式语气", "preference", "medium");
        memoryService.save(alice, false, "personal", key, topic + "：个人轻松语气", "preference", "high");

        List<AgentXMemoryEntity> injected = memoryService.forInjection(alice, topic, 8, 1200);

        List<AgentXMemoryEntity> sameKey = injected.stream()
                .filter(memory -> key.equals(memory.getKey())).toList();
        assertEquals(1, sameKey.size(), "个人同名记忆必须覆盖全局记忆");
        assertEquals(AgentXMemoryEntity.SCOPE_PERSONAL, sameKey.get(0).getScope());
        assertTrue(injected.get(0).getContent().contains("个人轻松语气"), "个人记忆优先注入");
    }

    @Test
    void deleteChecksOwnershipAndGlobalAdmin() {
        String alice = uniqueUser("alice");
        String bob = uniqueUser("bob");
        String key = "del-" + UUID.randomUUID();
        AgentXMemoryEntity personal = memoryService.save(alice, false, "personal", key, "待删除", "fact", "low");

        AgentXException denied = assertThrows(AgentXException.class,
                () -> memoryService.delete(bob, false, personal.getId()));
        assertEquals(AgentXException.CODE_FORBIDDEN, denied.getCode());

        memoryService.delete(alice, false, personal.getId());
        assertTrue(memoryRepository.findById(personal.getId()).isEmpty());
    }

    private boolean findKey(List<AgentXMemoryEntity> memories, String key) {
        return memories.stream().anyMatch(memory -> key.equals(memory.getKey()));
    }

    private String uniqueUser(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
