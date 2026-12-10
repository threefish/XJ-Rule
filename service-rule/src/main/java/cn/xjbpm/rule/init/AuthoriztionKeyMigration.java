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

package cn.xjbpm.rule.init;

import cn.xjbpm.rule.repository.AuthoriztionRepository;
import cn.xjbpm.rule.repository.entity.AuthoriztionEntity;
import cn.xjbpm.rule.utils.ApiKeyHasher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 把历史明文 API Key 迁移成 SHA-256 哈希。
 * <p>
 * 迁移后客户端仍使用原 Key，服务端每次校验时重新计算哈希；明文不再落库。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(0)
public class AuthoriztionKeyMigration implements ApplicationRunner {

    private final AuthoriztionRepository authoriztionRepository;

    @Override
    public void run(ApplicationArguments args) {
        int migrated = 0;
        for (AuthoriztionEntity entity : authoriztionRepository.findAll()) {
            String apiKey = entity.getApiKey();
            if (apiKey == null || apiKey.isBlank() || ApiKeyHasher.isHashed(apiKey)) {
                continue;
            }
            entity.setApiKey(ApiKeyHasher.hash(apiKey));
            authoriztionRepository.save(entity);
            migrated++;
        }
        if (migrated > 0) {
            log.info("API Key 哈希迁移完成: {} 条（客户端仍可使用原 Key）", migrated);
        }
    }
}
