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
package cn.xjbpm.rule.agentx.skill;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 启动预热：把内置技能镜像进全局技能目录。
 * <p>
 * 必须晚于 {@code InitBuiltinSkillRunner}（CommandLineRunner），ApplicationReadyEvent 阶段
 * 已在其后；失败只记日志，不阻塞启动。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
public class AgentXSkillBridgeWarmup implements ApplicationListener<ApplicationReadyEvent> {

    private final AgentXSkillBridge skillBridge;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        try {
            skillBridge.syncGlobal();
        } catch (Exception e) {
            log.warn("启动技能镜像预热失败: {}", e.getMessage());
        }
    }
}
