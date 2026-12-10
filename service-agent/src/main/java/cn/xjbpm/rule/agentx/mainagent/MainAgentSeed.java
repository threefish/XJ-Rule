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

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 主智能体基线内容。
 * <p>
 * 正文放在 {@code classpath:agentx/main-agent/}，便于随代码维护系统默认值与管理端
 * 「重置为默认」；读取失败时退回 {@link MainAgentProfile} 常量，保证主智能体始终可用。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
public class MainAgentSeed {

    public static final String DEFAULT_NAME = "企业智能助手";

    public record Seed(String name, String identity, String businessRules, String delegationStrategy) {

        public MainAgentProfile toProfile() {
            return new MainAgentProfile(identity, businessRules, delegationStrategy);
        }
    }

    public Seed defaults() {
        return new Seed(
                DEFAULT_NAME,
                load("agentx/main-agent/identity.md", MainAgentProfile.DEFAULT_IDENTITY),
                load("agentx/main-agent/rules.md", MainAgentProfile.DEFAULT_BUSINESS_RULES),
                load("agentx/main-agent/delegation.md", MainAgentProfile.DEFAULT_DELEGATION_STRATEGY));
    }

    private String load(String path, String fallback) {
        try {
            ClassPathResource resource = new ClassPathResource(path);
            try (var in = resource.getInputStream()) {
                String body = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!body.isEmpty()) {
                    return body;
                }
            }
        } catch (Exception e) {
            log.warn("读取主智能体基线正文失败，使用内置兜底: path={}, reason={}", path, e.getMessage());
        }
        return fallback;
    }
}
