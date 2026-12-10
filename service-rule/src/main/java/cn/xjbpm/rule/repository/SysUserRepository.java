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

import cn.xjbpm.rule.repository.entity.SysUserEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 系统用户数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface SysUserRepository extends JpaRepository<SysUserEntity, Long>, JpaSpecificationExecutor<SysUserEntity> {

    Optional<SysUserEntity> findByUsername(String username);

    Optional<SysUserEntity> findByUsernameAndDeletedFalse(String username);

    /** 含已删除用户：历史数据的归属信息仍需展示 */
    List<SysUserEntity> findByUsernameIn(Collection<String> usernames);

    /** 管理页按用户筛选归属：用户名或显示名包含关键字 */
    List<SysUserEntity> findByUsernameContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(String username, String displayName);

    boolean existsByUsernameIgnoreCaseAndDeletedFalse(String username);

    long countByRoleIdAndDeletedFalse(Long roleId);

    long countByRoleIdAndStatusAndDeletedFalse(Long roleId, String status);
}
