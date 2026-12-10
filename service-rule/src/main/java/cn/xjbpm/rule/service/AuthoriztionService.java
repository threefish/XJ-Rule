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

import cn.xjbpm.rule.listener.event.DisabledApiKeyEvent;
import cn.xjbpm.rule.repository.AuthoriztionRepository;
import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import cn.xjbpm.rule.utils.ApiKeyHasher;
import cn.xjbpm.rule.vo.AuthoriztionVO;
import lombok.AllArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Objects;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/11/27
 */
@Service
@AllArgsConstructor
public class AuthoriztionService {

    private final AuthoriztionRepository authoriztionRepository;
    private final ApplicationEventPublisher applicationEventPublisher;

    public Page<AuthoriztionEntity> findPage(String key, Pageable pageable) {
        if (StringUtils.hasText(key)) {
            // 页面搜索输入的是明文 Key，数据库只有哈希
            return authoriztionRepository.findAllByApiKey(ApiKeyHasher.hash(key), pageable);
        }
        return authoriztionRepository.findAll(pageable);
    }

    public AuthoriztionVO.SaveResult save(AuthoriztionVO.SaveRequest request) {
        AuthoriztionEntity entity = null;
        boolean updating = false;
        if (Objects.nonNull(request.getId())) {
            entity = authoriztionRepository.findById(request.getId()).orElse(null);
            updating = entity != null;
        }
        String plainKey = null;
        if (Objects.isNull(entity)) {
            entity = new AuthoriztionEntity();
            plainKey = ApiKeyHasher.generate();
            entity.setApiKey(ApiKeyHasher.hash(plainKey));
            entity.setEnabled(true);
        }
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setAuthoriztion(request.getAuthoriztion());
        entity.setMcpEnabled(Boolean.TRUE.equals(request.getMcpEnabled()));
        authoriztionRepository.save(entity);
        if (updating) {
            // 授权范围变更后必须立即失效缓存，否则旧规则会继续生效到缓存过期
            applicationEventPublisher.publishEvent(DisabledApiKeyEvent.create(entity.getApiKey()));
        }
        return new AuthoriztionVO.SaveResult(true, entity.getId(), plainKey);
    }

    /**
     * 重置 API Key：旧 Key 立即失效，明文只返回一次
     */
    @Transactional(rollbackFor = Exception.class)
    public AuthoriztionVO.SaveResult resetKey(Long id) {
        AuthoriztionEntity entity = authoriztionRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("API Key 不存在"));
        String plainKey = ApiKeyHasher.generate();
        entity.setApiKey(ApiKeyHasher.hash(plainKey));
        authoriztionRepository.save(entity);
        applicationEventPublisher.publishEvent(DisabledApiKeyEvent.create(entity.getApiKey()));
        return new AuthoriztionVO.SaveResult(true, entity.getId(), plainKey);
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean changeStatus(Long id, boolean enabled) {
        AuthoriztionEntity entity = authoriztionRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("API Key 不存在"));
        entity.setEnabled(enabled);
        authoriztionRepository.save(entity);
        if (!enabled) {
            applicationEventPublisher.publishEvent(DisabledApiKeyEvent.create(entity.getApiKey()));
        }
        return true;
    }

    /**
     * 按明文 Key 查找启用中的授权记录；数据库中保存的是 SHA-256 哈希。
     */
    public AuthoriztionEntity findByApiKey(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            return null;
        }
        // 只返回启用状态的 Key：缓存失效或重启后也不能让已禁用的 Key 复活
        return authoriztionRepository.findByApiKeyAndEnabledTrue(ApiKeyHasher.hash(apiKey)).orElse(null);
    }
}
