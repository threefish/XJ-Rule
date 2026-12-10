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

import cn.xjbpm.rule.repository.entity.AiProviderModelEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * AI 提供方模型数据访问层
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Repository
public interface AiProviderModelRepository extends JpaRepository<AiProviderModelEntity, Long> {

    List<AiProviderModelEntity> findByProviderIdOrderByIdAsc(Long providerId);

    List<AiProviderModelEntity> findAllByOrderByIdAsc();

    List<AiProviderModelEntity> findByProviderIdAndEnabledTrueOrderByIdAsc(Long providerId);

    Optional<AiProviderModelEntity> findByProviderIdAndModelId(Long providerId, String modelId);

    List<AiProviderModelEntity> findBySupportsVisionTrueAndEnabledTrue();

    /**
     * 选项列表用：只取展示需要的列，避免加载整行实体
     */
    List<EnabledModel> findByEnabledTrueOrderByProviderIdAscIdAsc();

    void deleteByProviderId(Long providerId);

    interface EnabledModel {

        Long getProviderId();

        String getModelId();

        String getAlias();

        String getPurpose();
    }
}
