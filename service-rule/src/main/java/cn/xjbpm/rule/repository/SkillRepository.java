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

import cn.xjbpm.rule.repository.entity.SkillEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 技能数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface SkillRepository extends JpaRepository<SkillEntity, Long>, JpaSpecificationExecutor<SkillEntity> {

    List<SkillEntity> findByEnabledTrueOrderBySortOrderAscIdAsc();

    List<SkillEntity> findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc();

    List<SkillEntity> findByEnabledTrueAndBuiltinFalseOrderBySortOrderAscIdAsc();

    List<SkillEntity> findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc(String ownerId);

    /**
     * 当前用户可见的启用技能：内置 + 本人创建
     */
    @Query("select s from SkillEntity s where s.enabled = true "
            + "and (s.builtin = true or s.ownerId = :owner) "
            + "order by s.sortOrder asc, s.id asc")
    List<SkillEntity> findVisibleEnabled(@Param("owner") String owner);

    /**
     * 按 ID 取技能，仅保留内置或本人创建的，用于过滤会话勾选
     */
    @Query("select s from SkillEntity s where s.id in :ids "
            + "and (s.builtin = true or s.ownerId = :owner)")
    List<SkillEntity> findOwnedOrBuiltinByIds(@Param("ids") List<Long> ids, @Param("owner") String owner);

    Optional<SkillEntity> findBySkillKey(String skillKey);

    boolean existsBySkillKey(String skillKey);
}
