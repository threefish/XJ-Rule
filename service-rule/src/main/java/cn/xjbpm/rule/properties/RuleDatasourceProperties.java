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
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * 数据源运行参数默认值。
 * <p>
 * 默认值只存在于 Java bean，管理员覆盖值统一落 {@code rule_flow_sys_config}（group = datasource）；
 * application.yml 不维护这些项，避免出现“页面改了但不生效”的第二份来源。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Configuration
@ConfigurationProperties(prefix = "rule.datasource")
@Data
@Validated
public class RuleDatasourceProperties {

    /**
     * 连接池空闲回收（分钟）；执行中的池不会被回收
     */
    private int poolIdleMinutes = 5;

    /**
     * 空闲扫描间隔（秒）；调度线程固定 5 秒 tick，按该间隔判断是否真正扫描
     */
    private int idleScanSeconds = 30;

    /**
     * 单池最大连接数；新建池时生效
     */
    private int poolMaxSize = 3;

    /**
     * 同时保留的连接池数量上限；超出后按 LRU 淘汰空闲池
     */
    private int poolMaxPools = 20;

    /**
     * AI 未指定 limit 时的默认返回行数
     */
    private int defaultMaxRows = 100;

    /**
     * 单次查询返回行数上限
     */
    private int maxRows = 500;

    /**
     * AI 未指定超时时的默认查询超时（秒）
     */
    private int defaultQueryTimeoutSeconds = 30;

    /**
     * 单次查询超时上限（秒）
     */
    private int maxQueryTimeoutSeconds = 300;
}
