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

import cn.xjbpm.rule.repository.entity.MainAgentDefinitionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 主智能体配置数据访问层。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface MainAgentDefinitionRepository extends JpaRepository<MainAgentDefinitionEntity, Long> {

    /** 管理页按「内置优先、创建先后」稳定排序 */
    List<MainAgentDefinitionEntity> findAllByOrderByBuiltinDescIdAsc();

    /** 默认主智能体：内置行优先，其次最早创建 */
    Optional<MainAgentDefinitionEntity> findFirstByEnabledTrueOrderByBuiltinDescIdAsc();

    Optional<MainAgentDefinitionEntity> findFirstByBuiltinTrueOrderByIdAsc();

    /** 单例时代的迁移入口：取最早一行补标为内置 */
    Optional<MainAgentDefinitionEntity> findFirstByOrderByIdAsc();
}
