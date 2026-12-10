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

package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.entity.MessageRouteEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/**
 * 消息路由数据访问层。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface MessageRouteRepository
        extends JpaRepository<MessageRouteEntity, Long>,
        JpaSpecificationExecutor<MessageRouteEntity> {

    List<MessageRouteEntity> findAllByConnectionId(Long connectionId);

    List<MessageRouteEntity> findAllByConnectionIdAndStatus(Long connectionId, TriggerStatus status);

    List<MessageRouteEntity> findAllByConnectionIdIn(Collection<Long> connectionIds);

    long countByConnectionId(Long connectionId);

    MessageRouteEntity findBySourceBindingId(Long sourceBindingId);

    void deleteAllByConnectionId(Long connectionId);

}
