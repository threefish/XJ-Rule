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

import cn.xjbpm.rule.repository.entity.SiteEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * 站点数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface SiteRepository extends JpaRepository<SiteEntity, Long>, JpaSpecificationExecutor<SiteEntity> {

    Optional<SiteEntity> findBySiteKey(String siteKey);

    boolean existsBySiteKey(String siteKey);

    boolean existsByAccessCodeHash(String accessCodeHash);

    long countByOwnerId(String ownerId);

    @Query("select coalesce(sum(s.totalSize), 0) from SiteEntity s where s.ownerId = :ownerId")
    long sumTotalSizeByOwnerId(@Param("ownerId") String ownerId);
}
