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

package cn.xjbpm.rule.runner;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.SkillRepository;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.service.BuiltinSkillLoader;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * 启动时播种技能基线
 * <p>
 * 只补种缺失的 skillKey，已存在的行（含用户改过的正文）不覆盖内容；
 * 基线把 builtin 由内置降级为可选时同步该标记。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class InitBuiltinSkillRunner implements CommandLineRunner {

    private final BuiltinSkillLoader builtinSkillLoader;
    private final SkillRepository skillRepository;
    private final RuleServiceProperties properties;

    @Override
    public void run(String... args) {
        int created = 0;
        for (BuiltinSkillLoader.BuiltinSkill def : builtinSkillLoader.loadAll().values()) {
            Optional<SkillEntity> existing = skillRepository.findBySkillKey(def.skillKey());
            if (existing.isPresent()) {
                syncBuiltinFlag(existing.get(), def);
                continue;
            }
            SkillEntity entity = new SkillEntity();
            entity.setSkillKey(def.skillKey());
            entity.setName(def.name());
            entity.setDescription(def.description());
            entity.setContent(def.content());
            entity.setCategory(def.category());
            entity.setSortOrder(0);
            entity.setEnabled(true);
            entity.setBuiltin(def.builtin());
            // 可选技能归 bootstrap 管理员；内置技能保持 null，全员共享
            if (!def.builtin()) {
                entity.setOwnerId(bootstrapOwner());
            }
            skillRepository.save(entity);
            created++;
            log.info("播种技能: key={}, name={}, builtin={}", def.skillKey(), def.name(), def.builtin());
        }
        log.info("技能基线播种完成，新增 {} 个", created);
    }

    /** 降级方向以基线为准；反向可能是用户自建的同标识技能，不能抢占 */
    private void syncBuiltinFlag(SkillEntity entity, BuiltinSkillLoader.BuiltinSkill def) {
        boolean markedBuiltin = Boolean.TRUE.equals(entity.getBuiltin());
        if (markedBuiltin == def.builtin()) {
            return;
        }
        if (def.builtin()) {
            log.warn("技能标识与内置基线冲突，未播种: skillKey={}, id={}, builtin={}",
                    def.skillKey(), entity.getId(), entity.getBuiltin());
            return;
        }
        entity.setBuiltin(false);
        if (entity.getOwnerId() == null || entity.getOwnerId().isBlank()) {
            // 降级后必须归属到 bootstrap 管理员，否则该技能在所有人对话中都不可见
            entity.setOwnerId(bootstrapOwner());
        }
        skillRepository.save(entity);
        log.info("基线将内置技能降级为可选技能: skillKey={}, id={}, name={}, owner={}",
                def.skillKey(), entity.getId(), entity.getName(), entity.getOwnerId());
    }

    private String bootstrapOwner() {
        return properties.getBootstrapAdminAccount();
    }
}
