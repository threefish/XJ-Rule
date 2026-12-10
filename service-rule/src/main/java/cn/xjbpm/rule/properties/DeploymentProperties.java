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
package cn.xjbpm.rule.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 部署形态声明。
 * <p>
 * 当前调度（Quartz RAM）、会话连接、SSE 缓冲、本地缓存与锁都在进程内，
 * 只支持单实例。{@code cluster} 在未显式确认（{@link #allowUnsafeCluster}）时直接启动失败，
 * 避免“看起来支持集群、实际功能随机失效”。
 */
@Data
@Component
@ConfigurationProperties(prefix = "rule.deployment")
public class DeploymentProperties {

    public static final String MODE_SINGLE = "single";
    public static final String MODE_CLUSTER = "cluster";

    /**
     * single（默认）或 cluster；其它值按单实例运行并告警
     */
    private String mode = MODE_SINGLE;

    /**
     * 显式确认“以进程内状态运行多实例”。
     * <p>
     * 未开启时 {@code mode=cluster} 会直接启动失败：当前调度、会话、SSE、交互等待、取消标记与锁
     * 都在进程内，多实例会出现定时任务重复触发、会话串线、SSE 重连落到错误实例。
     * 只有在自行外置这些状态后才能开启，并必须配合粘性会话。
     */
    private boolean allowUnsafeCluster = false;

    public boolean isCluster() {
        return MODE_CLUSTER.equalsIgnoreCase(mode);
    }

    public boolean isKnownMode() {
        return MODE_SINGLE.equalsIgnoreCase(mode) || MODE_CLUSTER.equalsIgnoreCase(mode);
    }
}
