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

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.hibernate.validator.constraints.Length;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/**
 * @author 黄川 huchuc@vip.qq.com
 * date: 2025/12/11
 */
@Configuration
@ConfigurationProperties(prefix = "service")
@Data
@Validated
public class RuleServiceProperties {

    /**
     * 演示模式
     */
    private Boolean demoMode = false;

    /**
     * 首次启动时创建的初始管理员账号；仅在库中没有任何管理员时生效
     */
    @NotBlank
    @Length(min = 3, max = 64)
    private String bootstrapAdminAccount = "superadmin";

    /**
     * 初始管理员密码；仅在首次创建时使用，后续不再参与登录校验
     */
    @NotBlank
    @Length(min = 8, max = 64)
    private String bootstrapAdminPassword = "superadmin";

    @Length(min = 32, max = 64)
    private String jwtSecret = "h2g24j#1asda2g2g24j#1asda2g24j#1asda";

    /**
     * 访问令牌有效期（分钟）
     */
    @Min(1)
    private Integer jwtAccessExpireMinutes = 480;

    /**
     * 刷新令牌有效期（分钟），默认 7 天
     */
    @Min(1)
    private Integer jwtRefreshExpireMinutes = 10080;

    /**
     * 网页缓存 TTL（小时）
     */
    private Integer webCacheTtlHours = 24;

    /**
     * 网页缓存保留天数
     */
    private Integer webCacheRetentionDays = 7;

    /**
     * 网页缓存最大大小（MB）
     */
    private Integer webCacheMaxSizeMb = 100;

    /**
     * 附件公开访问码有效期（小时）；0 表示不过期，兼容既有分享链接
     */
    private Integer attachmentAccessCodeTtlHours = 0;

    /**
     * 单个 IP 每分钟允许的附件访问码请求数，超过返回 429
     */
    private Integer attachmentAccessRateLimitPerMinute = 10;

    /**
     * 单会话附件数量上限（含用户上传与 AI 生成）；0 表示不限制
     */
    @Min(0)
    private Integer chatMaxFilesPerSession = 100;

    /**
     * 单会话附件总大小上限（MB，含用户上传与 AI 生成）；0 表示不限制
     */
    @Min(0)
    private Integer chatMaxTotalSizeMb = 200;

    /**
     * 自动化 RUNNING 状态超过该分钟数视为进程中断，下次触发时标记失败并允许重新抢占
     */
    @Min(1)
    private Integer automationRunningTimeoutMinutes = 120;

    /**
     * SKIPPED 执行记录保留天数，超过后在下次并发跳过时清理，避免记录无限增长
     */
    @Min(1)
    private Integer automationSkippedRetentionDays = 7;

}