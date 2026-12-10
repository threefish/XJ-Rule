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

import cn.xjbpm.rule.manager.DbConnectionPoolManager;
import cn.xjbpm.rule.properties.RuleDatasourceProperties;
import cn.xjbpm.rule.repository.DbConnectionRepository;
import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 数据源可用性判定：决定 AgentX 是否下发 DB 工具。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class DbConnectionServiceTest {

    private final DbConnectionRepository repository = mock(DbConnectionRepository.class);
    private final DbConnectionService service = new DbConnectionService(repository,
            mock(DbConnectionPoolManager.class), mock(RuleDatasourceProperties.class));

    private static final UserContext.CurrentUser ADMIN =
            new UserContext.CurrentUser("admin", "ADMIN", true);
    private static final UserContext.CurrentUser USER =
            new UserContext.CurrentUser("alice", "USER", false);

    @Test
    void unavailableWhenNoEnabledConnection() {
        when(repository.findByEnabledTrue()).thenReturn(List.of());

        assertFalse(service.anyAccessible(ADMIN));
        assertFalse(service.anyAccessible(USER));
    }

    @Test
    void adminSeesAnyEnabledConnection() {
        when(repository.findByEnabledTrue()).thenReturn(List.of(connection(false)));

        assertTrue(service.anyAccessible(ADMIN));
    }

    @Test
    void normalUserRequiresUserAccess() {
        when(repository.findByEnabledTrue()).thenReturn(List.of(connection(false)));
        assertFalse(service.anyAccessible(USER));

        when(repository.findByEnabledTrue()).thenReturn(List.of(connection(false), connection(true)));
        assertTrue(service.anyAccessible(USER));
    }

    @Test
    void missingIdentityCountsAsUnavailable() {
        when(repository.findByEnabledTrue()).thenReturn(List.of(connection(true)));

        assertFalse(service.anyAccessible(null));
    }

    private static DbConnectionEntity connection(boolean allowUserAccess) {
        DbConnectionEntity entity = new DbConnectionEntity();
        entity.setAllowUserAccess(allowUserAccess);
        return entity;
    }
}
