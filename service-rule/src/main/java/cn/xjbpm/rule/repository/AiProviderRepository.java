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

import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * AI 模型提供商数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AiProviderRepository extends JpaRepository<AiProviderEntity, Long>, JpaSpecificationExecutor<AiProviderEntity> {

    List<AiProviderEntity> findByEnabledTrue();

    /**
     * 选项列表用：只取 id 与名称，避免把加密后的 apiKey 一起解密出来
     */
    List<EnabledProvider> findByEnabledTrueOrderByNameAscIdAsc();

    interface EnabledProvider {

        Long getId();

        String getName();
    }
}
