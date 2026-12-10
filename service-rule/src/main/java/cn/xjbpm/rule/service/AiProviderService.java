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

package cn.xjbpm.rule.service;

import cn.xjbpm.rule.repository.AiProviderRepository;
import cn.xjbpm.rule.repository.entity.AiProviderEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.AiProviderVO;
import jakarta.persistence.criteria.Predicate;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * AI 模型提供商服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@AllArgsConstructor
public class AiProviderService {

    private final AiProviderRepository aiProviderRepository;
    private final EgressPolicy egressPolicy;

    public Page<AiProviderEntity> findPage(AiProviderVO.PageQuery request, Pageable pageable) {
        Specification<AiProviderEntity> specification = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(request.getName())) {
                predicates.add(cb.like(FieldUtil.field(root, AiProviderEntity::getName), "%" + request.getName() + "%"));
            }
            if (Objects.nonNull(request.getEnabled())) {
                predicates.add(cb.equal(FieldUtil.field(root, AiProviderEntity::getEnabled), request.getEnabled()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return aiProviderRepository.findAll(specification, pageable);
    }

    public Long save(AiProviderVO.Save request) {
        egressPolicy.checkLlm(request.getBaseUrl());
        AiProviderEntity entity;
        if (request.getId() != null) {
            entity = aiProviderRepository.findById(request.getId()).orElse(new AiProviderEntity());
        } else {
            entity = new AiProviderEntity();
        }
        entity.setName(request.getName());
        entity.setBaseUrl(request.getBaseUrl());
        if (StringUtils.hasText(request.getApiKey())) {
            entity.setApiKey(request.getApiKey());
        }
        entity.setDefaultModel(request.getDefaultModel());
        entity.setEnabled(request.getEnabled());
        entity.setConfig(request.getConfig());
        aiProviderRepository.save(entity);
        return entity.getId();
    }

    public AiProviderVO.Details details(Long id) {
        AiProviderEntity entity = aiProviderRepository.findById(id).orElse(null);
        return AiProviderVO.Details.createDetailsView(entity);
    }

    public void delete(Long id) {
        aiProviderRepository.deleteById(id);
    }

    public List<AiProviderEntity> listEnabled() {
        return aiProviderRepository.findByEnabledTrue();
    }

    public List<AiProviderEntity> findAll() {
        return aiProviderRepository.findAll();
    }
}
