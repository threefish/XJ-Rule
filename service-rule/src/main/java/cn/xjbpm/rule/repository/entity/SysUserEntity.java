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

package cn.xjbpm.rule.repository.entity;

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.LocalDateTime;

/**
 * 系统用户
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "sys_user", indexes = {
        @Index(name = "idx_sys_user_role", columnList = "role_id")
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class SysUserEntity {

    public static final String STATUS_ENABLED = "ENABLED";
    public static final String STATUS_DISABLED = "DISABLED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 登录名，创建后不可修改
     */
    @Column(name = "username", nullable = false, unique = true, length = 64)
    private String username;

    @JsonIgnore
    @ToString.Exclude
    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    @Column(name = "display_name", length = 64)
    private String displayName;

    /**
     * 单角色，逻辑外键 sys_role.id
     */
    @Column(name = "role_id", nullable = false)
    private Long roleId;

    /**
     * ENABLED / DISABLED
     */
    @Column(name = "status", nullable = false, length = 16)
    private String status = STATUS_ENABLED;

    /**
     * 初始管理员不可删除、不可停用
     */
    @Column(name = "builtin", nullable = false)
    private Boolean builtin = false;

    @Column(name = "deleted", nullable = false)
    private Boolean deleted = false;

    /**
     * 令牌版本：改密、重置密码、改角色、停用/删除时递增，使已签发的 Access/Refresh Token 立即失效
     */
    @Column(name = "token_version", nullable = false)
    private Long tokenVersion = 0L;

    /**
     * 首次登录/重置密码后是否必须先改密
     */
    @Column(name = "must_change_password", nullable = false)
    private Boolean mustChangePassword = false;

    /**
     * 长任务完成通知使用的消息通道 id，空表示只做站内提醒
     */
    @Column(name = "notify_channel_id")
    private Long notifyChannelId;

    @Column(name = "last_login_at")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime lastLoginAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updatedAt;
}
