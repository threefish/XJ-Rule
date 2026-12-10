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

/**
 * 触发器仓库接口
 */
package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.repository.entity.TriggerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/**
 * TriggerRepository数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface TriggerRepository
        extends JpaRepository<TriggerEntity, Long>,
        JpaSpecificationExecutor<TriggerEntity> {

    List<TriggerEntity> findAllByTypeInAndMigratedConnectionIdIsNull(Collection<TriggerMode> types);

}
