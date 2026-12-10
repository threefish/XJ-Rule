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

import cn.xjbpm.rule.repository.entity.DbConnectionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * AI 直连数据源数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface DbConnectionRepository extends JpaRepository<DbConnectionEntity, Long>,
        JpaSpecificationExecutor<DbConnectionEntity> {

    Optional<DbConnectionEntity> findByName(String name);

    boolean existsByName(String name);

    boolean existsByNameAndIdNot(String name, Long id);

    List<DbConnectionEntity> findByEnabledTrue();
}
