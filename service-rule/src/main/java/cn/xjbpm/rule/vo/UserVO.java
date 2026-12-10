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

package cn.xjbpm.rule.vo;

import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.constant.TimeFormats;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 用户管理视图对象
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class UserVO {

    @Data
    public static class Query {
        private String username;
        private String displayName;
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long roleId;
        private String status;
    }

    @Data
    public static class SaveRequest {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotBlank
        @Size(min = 3, max = 64)
        private String username;

        @Size(max = 64)
        private String displayName;

        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long roleId;

        /**
         * 仅新建时必填
         */
        @Size(min = 12, max = 64)
        private String password;
    }

    @Data
    public static class ChangePasswordRequest {
        @NotBlank
        private String currentPassword;

        @NotBlank
        @Size(min = 12, max = 64)
        private String newPassword;
    }

    @Data
    public static class UpdateProfileRequest {
        @Size(max = 64)
        private String displayName;
    }

    @Data
    public static class ResetPasswordRequest {
        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
    }

    @Data
    public static class ToggleRequest {
        @NotNull
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;

        @NotNull
        private Boolean enabled;
    }

    @Data
    public static class ListItem {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String username;
        private String displayName;
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long roleId;
        private String roleCode;
        private String roleName;
        private String status;
        private Boolean builtin;

        /**
         * 账号维度是否因登录失败次数过多被锁定
         */
        private Boolean locked;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime lastLoginAt;

        @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
        private LocalDateTime createdAt;

        public static ListItem fromEntity(SysUserEntity entity, SysRoleEntity role, boolean locked) {
            if (entity == null) {
                return null;
            }
            ListItem item = new ListItem();
            item.setId(entity.getId());
            item.setUsername(entity.getUsername());
            item.setDisplayName(entity.getDisplayName());
            item.setRoleId(entity.getRoleId());
            item.setStatus(entity.getStatus());
            item.setBuiltin(entity.getBuiltin());
            item.setLocked(locked);
            item.setLastLoginAt(entity.getLastLoginAt());
            item.setCreatedAt(entity.getCreatedAt());
            if (role != null) {
                item.setRoleCode(role.getCode());
                item.setRoleName(role.getName());
            }
            return item;
        }
    }

    @Data
    public static class RoleOption {
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        private Long id;
        private String code;
        private String name;

        public static List<RoleOption> fromEntities(List<SysRoleEntity> roles) {
            return roles.stream().map(role -> {
                RoleOption option = new RoleOption();
                option.setId(role.getId());
                option.setCode(role.getCode());
                option.setName(role.getName());
                return option;
            }).toList();
        }
    }
}
