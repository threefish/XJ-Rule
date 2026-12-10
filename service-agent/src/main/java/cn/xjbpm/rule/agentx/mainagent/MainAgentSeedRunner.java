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
package cn.xjbpm.rule.agentx.mainagent;

import cn.xjbpm.rule.repository.MainAgentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.MainAgentDefinitionEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时补种系统内置主智能体。
 * <p>
 * 只在缺少内置行时写入基线，不覆盖管理员的修改；单例版本遗留的配置行会被补标为内置，
 * 保留用户已保存的内容。失败只记日志，不阻塞应用启动（对话侧读取失败会退回代码基线）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MainAgentSeedRunner implements ApplicationRunner {

    private final MainAgentDefinitionRepository repository;
    private final MainAgentSeed seed;

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (repository.findFirstByBuiltinTrueOrderByIdAsc().isPresent()) {
                return;
            }
            MainAgentDefinitionEntity legacy = repository.findFirstByOrderByIdAsc().orElse(null);
            if (legacy != null) {
                legacy.setBuiltin(true);
                if (legacy.getEnabled() == null) {
                    legacy.setEnabled(true);
                }
                repository.save(legacy);
                log.info("主智能体配置迁移完成: id={}, 状态=单例行已标记为系统内置", legacy.getId());
                return;
            }
            MainAgentSeed.Seed baseline = seed.defaults();
            MainAgentDefinitionEntity entity = new MainAgentDefinitionEntity();
            entity.setName(baseline.name());
            entity.setIdentity(baseline.identity());
            entity.setBusinessRules(baseline.businessRules());
            entity.setDelegationStrategy(baseline.delegationStrategy());
            entity.setBuiltin(true);
            entity.setEnabled(true);
            repository.save(entity);
            log.info("主智能体配置补种完成: id={}", entity.getId());
        } catch (Exception e) {
            log.warn("主智能体配置补种失败，跳过: reason={}", e.getMessage(), e);
        }
    }
}
