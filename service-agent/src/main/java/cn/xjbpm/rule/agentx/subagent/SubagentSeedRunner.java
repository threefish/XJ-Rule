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
package cn.xjbpm.rule.agentx.subagent;

import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时补种内置子智能体。
 * <p>
 * 只按 {@code agent_key} 补齐缺失项，不覆盖管理员的修改；补种失败只记日志，
 * 不阻塞应用启动（管理页仍可手动创建）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubagentSeedRunner implements ApplicationRunner {

    private final SubagentDefinitionRepository repository;
    private final SubagentSeed seed;

    @Override
    public void run(ApplicationArguments args) {
        try {
            int inserted = 0;
            for (SubagentSeed.Seed baseline : seed.all()) {
                if (repository.findByAgentKey(baseline.agentKey()).isPresent()) {
                    continue;
                }
                SubagentDefinitionEntity entity = new SubagentDefinitionEntity();
                entity.setAgentKey(baseline.agentKey());
                entity.setName(baseline.name());
                entity.setDescription(baseline.description());
                entity.setBody(baseline.body());
                entity.setToolScope(SubagentDefinitionService.joinTools(baseline.toolScope()));
                entity.setAllowWrite(baseline.allowWrite());
                entity.setMaxTurns(baseline.maxTurns());
                entity.setEnabled(true);
                entity.setBuiltin(true);
                entity.setSortOrder(baseline.sortOrder());
                repository.save(entity);
                inserted++;
            }
            if (inserted > 0) {
                log.info("内置子智能体补种完成: inserted={}", inserted);
            }
        } catch (Exception e) {
            log.warn("内置子智能体补种失败，跳过: reason={}", e.getMessage(), e);
        }
    }
}
