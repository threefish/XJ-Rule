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
package cn.xjbpm.rule.agentx.config;

import cn.xjbpm.rule.properties.RuleProperties;
import io.agentscope.extensions.jdbc.JdbcDistributedStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Optional;

/**
 * AgentX 共享存储与目录。
 * <p>
 * 框架存储按需初始化：数据库方言或权限异常只影响分布式能力，不阻塞应用启动；
 * 初始化失败后退化为单机内存状态库，前端仍可对话，只是重启后会话上下文丢失。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentXBeans {

    private final DataSource dataSource;
    private final AgentXProperties properties;
    private final RuleProperties ruleProperties;

    private volatile JdbcDistributedStore distributedStore;
    private volatile boolean storeInitFailed;

    /** 分布式存储；不可用时返回空，由调用方退化到内存实现。 */
    public Optional<JdbcDistributedStore> distributedStore() {
        JdbcDistributedStore current = distributedStore;
        if (current != null) {
            return Optional.of(current);
        }
        if (storeInitFailed) {
            return Optional.empty();
        }
        synchronized (this) {
            if (distributedStore != null) {
                return Optional.of(distributedStore);
            }
            if (storeInitFailed) {
                return Optional.empty();
            }
            try {
                distributedStore = JdbcDistributedStore.create(dataSource);
                log.info("AgentX 框架存储初始化完成（agentscope_* 表就绪）");
                return Optional.of(distributedStore);
            } catch (Exception e) {
                storeInitFailed = true;
                log.warn("AgentX 框架存储初始化失败，本次进程内退化为内存状态库: {}", e.getMessage(), e);
                return Optional.empty();
            }
        }
    }

    /** 框架 workspace 根目录：附件根目录 + 配置路径。 */
    public Path workspaceRoot() {
        return Paths.get(ruleProperties.getAttachmentPath())
                .resolve(properties.getWorkspacePath())
                .toAbsolutePath()
                .normalize();
    }

    /** 单用户 workspace；用户名里的非法路径字符统一替换，避免越出根目录。 */
    public Path userWorkspace(String username) {
        return workspaceRoot().resolve(sanitize(username)).normalize();
    }

    /** 全局技能目录：最低优先级技能层，个人同名技能覆盖它。 */
    public Path globalSkillsDir() {
        return Paths.get(ruleProperties.getAttachmentPath())
                .resolve(properties.getGlobalSkillsPath())
                .toAbsolutePath()
                .normalize();
    }

    /** 文件产出根目录：按用户/会话分层，便于整体清理与迁移。 */
    public Path artifactRoot() {
        return Paths.get(ruleProperties.getAttachmentPath())
                .resolve(properties.getArtifactPath())
                .toAbsolutePath()
                .normalize();
    }

    /** 单用户产出目录。 */
    public Path userArtifacts(String username) {
        return artifactRoot().resolve(sanitize(username)).normalize();
    }

    private String sanitize(String username) {
        if (username == null || username.isBlank()) {
            return "_anonymous";
        }
        return username.replaceAll("[^a-zA-Z0-9._-]", "_");
    }
}
