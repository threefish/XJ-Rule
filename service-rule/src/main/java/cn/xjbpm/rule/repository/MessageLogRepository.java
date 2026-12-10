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

import cn.xjbpm.rule.repository.entity.MessageLogEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

/**
 * 消息推送日志数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface MessageLogRepository extends JpaRepository<MessageLogEntity, Long>, JpaSpecificationExecutor<MessageLogEntity> {
}
