/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.repository;

import cn.xjbpm.rule.repository.entity.SysConfigEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

/**
 * 系统配置覆盖项数据访问层。
 * <p>
 * 只允许被 {@code SysConfigService} 的启动加载、保存、重置和版本轮询调用，
 * 业务代码不得直接依赖本仓库，否则会破坏“读配置不查库”的约束。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public interface SysConfigRepository extends JpaRepository<SysConfigEntity, Long> {

    Optional<SysConfigEntity> findByConfigKey(String configKey);

    boolean existsByConfigKey(String configKey);

    List<SysConfigEntity> findAllByOrderByGroupNameAscSortOrderAsc();

    @Query("SELECT MAX(c.version) FROM SysConfigEntity c")
    Long findMaxVersion();
}
