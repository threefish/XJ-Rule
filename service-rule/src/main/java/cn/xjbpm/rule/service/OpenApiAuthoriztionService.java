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

import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.error.AuthoriztionConstant;
import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import cn.xjbpm.rule.utils.ApiKeyHasher;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.util.AntPathMatcher;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/12/5
 */
@Service
@AllArgsConstructor
public class OpenApiAuthoriztionService {

    private final static Cache<String, TokenAuth> cache = CacheBuilder.newBuilder()
            .maximumSize(100)
            .expireAfterWrite(1, TimeUnit.HOURS)
            .build();


    private final AuthoriztionService authoriztionService;
    private final AntPathMatcher antPathMatcher = new AntPathMatcher();

    /**
     * 验证API密钥是否有权限访问指定规则流
     *
     * @param apiKey      API密钥
     * @param ruleFlowKey 规则流唯一标识
     * @return 是否有权限
     */
    public boolean validate(String apiKey, String ruleFlowKey) {
        if (apiKey == null || apiKey.isBlank() || ruleFlowKey == null || ruleFlowKey.isBlank()) {
            return false;
        }
        TokenAuth tokenAuth;
        String cacheKey = ApiKeyHasher.hash(apiKey);
        try {
            tokenAuth = getTokenAuth(cacheKey, apiKey);
        } catch (RuntimeException e) {
            // Key 不存在或已禁用：按未授权处理，不能把内部异常暴露成 500
            return false;
        }
        if (tokenAuth.getRules() == null) {
            return false;
        }
        for (String rule : tokenAuth.getRules()) {
            if (antPathMatcher.match(rule, ruleFlowKey)) {
                return true;
            }
        }
        // 没有任何一条授权规则匹配时必须拒绝，不能无条件放行
        return false;
    }

    /**
     * 解析 MCP 认证：只有启用且勾选了「允许 MCP」的 Key 才返回授权规则，否则返回 null。
     * 规则本身仍按 flowKey 的 Ant 通配匹配，与 OpenAPI 共用同一份 authoriztion。
     */
    public List<String> resolveMcpRules(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return null;
        }
        try {
            TokenAuth tokenAuth = getTokenAuth(ApiKeyHasher.hash(apiKey), apiKey);
            if (!Boolean.TRUE.equals(tokenAuth.getMcpEnabled())) {
                return null;
            }
            return tokenAuth.getRules();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private TokenAuth getTokenAuth(String cacheKey, String plainApiKey) {
        try {
            return cache.get(cacheKey, () -> {
                AuthoriztionEntity entity = authoriztionService.findByApiKey(plainApiKey);
                if (Objects.nonNull(entity)) {
                    TokenAuth tokenAuth = new TokenAuth();
                    tokenAuth.setApiKey(entity.getApiKey());
                    tokenAuth.setMcpEnabled(Boolean.TRUE.equals(entity.getMcpEnabled()));
                    tokenAuth.setRules(JsonUtils.json2List(entity.getAuthoriztion(), String.class));
                    return tokenAuth;
                }
                throw new RuntimeException(AuthoriztionConstant.TOKEN_ERROR);
            });
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException("缓存加载失败: " + e.getMessage(), e);
        }
    }

    /**
     * 按哈希清理缓存；变更事件携带的是数据库中的哈希值
     */
    public void invalidate(String apiKeyHash) {
        cache.invalidate(apiKeyHash);
    }

    @Data
    public class TokenAuth {
        private String apiKey;
        private Boolean mcpEnabled;
        private List<String> rules;
    }

}