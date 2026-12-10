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

package cn.xjbpm.rule.service;

import cn.hutool.core.util.StrUtil;
import cn.xjbpm.rule.properties.AuthProperties;
import cn.xjbpm.rule.repository.MessageChannelRepository;
import cn.xjbpm.rule.repository.SysRoleRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.MessageChannelEntity;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.vo.LoginVO;
import cn.xjbpm.rule.vo.UserVO;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 系统用户服务：认证、资料、用户管理
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SysUserService {

    /**
     * 保留用户名，禁止注册
     */
    private static final String RESERVED_SYSTEM = "system";

    private final SysUserRepository sysUserRepository;
    private final SysRoleRepository sysRoleRepository;
    private final SysRoleService sysRoleService;
    private final MessageChannelRepository messageChannelRepository;
    private final PasswordEncoder passwordEncoder;
    private final PasswordPolicy passwordPolicy;
    private final AuthProperties authProperties;

    private volatile String dummyHash;

    public record UserWithRole(SysUserEntity user, SysRoleEntity role) {

        public String roleCode() {
            return role == null ? SysRoleEntity.CODE_USER : role.getCode();
        }

        public boolean admin() {
            return SysRoleEntity.CODE_ADMIN.equals(roleCode());
        }
    }

    /**
     * 按用户名查询可用用户（未删除且启用），找不到返回 null。
     * 登录拦截器每次请求都会调用，保证停用/删除立即生效。
     */
    @Transactional(readOnly = true)
    public UserWithRole findActive(String username) {
        if (StrUtil.isBlank(username)) {
            return null;
        }
        SysUserEntity user = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username)).orElse(null);
        if (user == null || !SysUserEntity.STATUS_ENABLED.equals(user.getStatus())) {
            return null;
        }
        SysRoleEntity role = sysRoleService.get(user.getRoleId());
        if (role == null) {
            log.warn("用户角色不存在: username={}, roleId={}", user.getUsername(), user.getRoleId());
            return null;
        }
        return new UserWithRole(user, role);
    }

    /**
     * 登录认证；失败统一抛出同样的提示，避免暴露账号是否存在。
     */
    @Transactional
    public UserWithRole authenticate(String username, String rawPassword) {
        String normalized = normalize(username);
        SysUserEntity user = StrUtil.isBlank(normalized) ? null
                : sysUserRepository.findByUsernameAndDeletedFalse(normalized).orElse(null);
        if (user == null || !passwordEncoder.matches(rawPassword == null ? "" : rawPassword, user.getPasswordHash())) {
            // 用户不存在时也做一次比对，抹平时序差异
            passwordEncoder.matches(rawPassword == null ? "" : rawPassword, dummyHash());
            throw new IllegalArgumentException("账号或密码错误");
        }
        if (!SysUserEntity.STATUS_ENABLED.equals(user.getStatus())) {
            throw new IllegalArgumentException("账号已停用，请联系管理员");
        }
        SysRoleEntity role = sysRoleService.get(user.getRoleId());
        if (role == null) {
            throw new IllegalArgumentException("账号角色异常，请联系管理员");
        }
        user.setLastLoginAt(LocalDateTime.now());
        sysUserRepository.save(user);
        return new UserWithRole(user, role);
    }

    @Transactional(readOnly = true)
    public LoginVO.Profile profile(String username) {
        SysUserEntity user = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username))
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        SysRoleEntity role = sysRoleService.get(user.getRoleId());
        return LoginVO.Profile.builder()
                .username(user.getUsername())
                .displayName(resolveDisplayName(user.getDisplayName(), user.getUsername()))
                .roleCode(role == null ? SysRoleEntity.CODE_USER : role.getCode())
                .roleName(role == null ? "普通用户" : role.getName())
                .mustChangePassword(isPasswordChangeRequired(user))
                .notifyChannelId(user.getNotifyChannelId())
                .build();
    }

    public boolean isPasswordChangeRequired(SysUserEntity user) {
        return authProperties.isForcePasswordChangeOnFirstLogin()
                && Boolean.TRUE.equals(user.getMustChangePassword());
    }

    @Transactional(readOnly = true)
    public Page<SysUserEntity> page(UserVO.Query query, int number, int size) {
        UserVO.Query condition = query == null ? new UserVO.Query() : query;
        Specification<SysUserEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.isFalse(root.get("deleted")));
            if (StrUtil.isNotBlank(condition.getUsername())) {
                predicates.add(cb.like(cb.lower(root.get("username")),
                        "%" + condition.getUsername().trim().toLowerCase(Locale.ROOT) + "%"));
            }
            if (StrUtil.isNotBlank(condition.getDisplayName())) {
                predicates.add(cb.like(root.get("displayName"), "%" + condition.getDisplayName().trim() + "%"));
            }
            if (condition.getRoleId() != null) {
                predicates.add(cb.equal(root.get("roleId"), condition.getRoleId()));
            }
            if (StrUtil.isNotBlank(condition.getStatus())) {
                predicates.add(cb.equal(root.get("status"), condition.getStatus().trim()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        int safeSize = Math.min(Math.max(size, 1), 200);
        Pageable pageable = PageRequest.of(Math.max(number, 0), safeSize, Sort.by(Sort.Direction.ASC, "id"));
        return sysUserRepository.findAll(spec, pageable);
    }

    /**
     * 角色 id -> 角色，用于列表展示
     */
    @Transactional(readOnly = true)
    public Map<Long, SysRoleEntity> roleMap() {
        return sysRoleRepository.findAll().stream()
                .collect(Collectors.toMap(SysRoleEntity::getId, Function.identity(), (a, b) -> a));
    }

    @Transactional
    public SysUserEntity save(UserVO.SaveRequest request) {
        SysRoleEntity role = sysRoleService.require(request.getRoleId());
        if (request.getId() == null) {
            return create(request, role);
        }
        return update(request, role);
    }

    private SysUserEntity create(UserVO.SaveRequest request, SysRoleEntity role) {
        String username = normalize(request.getUsername());
        validateUsername(username);
        if (sysUserRepository.existsByUsernameIgnoreCaseAndDeletedFalse(username)) {
            throw new IllegalArgumentException("用户名已存在");
        }
        if (StrUtil.isBlank(request.getPassword())) {
            throw new IllegalArgumentException("初始密码不能为空");
        }
        passwordPolicy.validate(request.getPassword(), username);
        SysUserEntity entity = new SysUserEntity();
        entity.setUsername(username);
        entity.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        entity.setDisplayName(resolveDisplayName(request.getDisplayName(), username));
        entity.setRoleId(role.getId());
        entity.setStatus(SysUserEntity.STATUS_ENABLED);
        entity.setBuiltin(false);
        entity.setDeleted(false);
        entity.setMustChangePassword(true);
        SysUserEntity saved = sysUserRepository.save(entity);
        log.info("新建用户: username={}, role={}", saved.getUsername(), role.getCode());
        return saved;
    }

    private SysUserEntity update(UserVO.SaveRequest request, SysRoleEntity role) {
        SysUserEntity entity = requireExisting(request.getId());
        if (StrUtil.isNotBlank(request.getUsername())
                && !entity.getUsername().equalsIgnoreCase(request.getUsername().trim())) {
            throw new IllegalArgumentException("用户名不可修改");
        }
        boolean wasAdmin = isAdminRole(entity.getRoleId());
        boolean willAdmin = SysRoleEntity.CODE_ADMIN.equals(role.getCode());
        if (Boolean.TRUE.equals(entity.getBuiltin()) && wasAdmin && !willAdmin) {
            throw new IllegalArgumentException("初始管理员不能改为普通用户");
        }
        if (wasAdmin && !willAdmin && countOtherEnabledAdmins(entity.getId()) == 0) {
            throw new IllegalArgumentException("至少需要保留一个可用的管理员");
        }
        entity.setDisplayName(resolveDisplayName(request.getDisplayName(), entity.getUsername()));
        if (!role.getId().equals(entity.getRoleId())) {
            entity.setRoleId(role.getId());
            bumpTokenVersion(entity);
            log.info("角色变更，撤销旧令牌: username={}, role={}", entity.getUsername(), role.getCode());
        }
        return sysUserRepository.save(entity);
    }

    /**
     * 重置为系统生成的随机密码，返回明文供管理员一次性告知用户
     */
    @Transactional
    public String resetPassword(UserVO.ResetPasswordRequest request) {
        SysUserEntity entity = requireExisting(request.getId());
        String password = passwordPolicy.generateRandom();
        entity.setPasswordHash(passwordEncoder.encode(password));
        entity.setMustChangePassword(true);
        bumpTokenVersion(entity);
        sysUserRepository.save(entity);
        log.info("重置用户密码: username={}", entity.getUsername());
        return password;
    }

    /**
     * 自助改密：校验当前密码，改后撤销全部旧令牌
     */
    @Transactional
    public void changePassword(String username, UserVO.ChangePasswordRequest request) {
        SysUserEntity entity = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username))
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        if (!passwordEncoder.matches(request.getCurrentPassword(), entity.getPasswordHash())) {
            throw new IllegalArgumentException("当前密码不正确");
        }
        if (passwordEncoder.matches(request.getNewPassword(), entity.getPasswordHash())) {
            throw new IllegalArgumentException("新密码不能与当前密码相同");
        }
        passwordPolicy.validate(request.getNewPassword(), entity.getUsername());
        entity.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        entity.setMustChangePassword(false);
        bumpTokenVersion(entity);
        sysUserRepository.save(entity);
        log.info("用户自助改密: username={}", entity.getUsername());
    }

    @Transactional
    public void updateDisplayName(String username, String displayName) {
        SysUserEntity entity = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username))
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        entity.setDisplayName(resolveDisplayName(displayName, entity.getUsername()));
        sysUserRepository.save(entity);
    }

    /**
     * 设置长任务完成通知通道；只允许绑定本人名下的通道，null 表示关闭推送。
     */
    @Transactional
    public void updateNotifyChannel(String username, Long channelId) {
        SysUserEntity entity = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username))
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        if (channelId != null) {
            MessageChannelEntity channel = messageChannelRepository.findById(channelId).orElse(null);
            if (channel == null || !normalize(username).equals(channel.getOwnerId())) {
                throw new IllegalArgumentException("消息通道不存在或不属于当前用户");
            }
        }
        entity.setNotifyChannelId(channelId);
        sysUserRepository.save(entity);
    }

    /**
     * 退出登录：递增版本使当前及之前签发的所有令牌失效
     */
    @Transactional
    public void revokeTokens(String username) {
        SysUserEntity entity = sysUserRepository.findByUsernameAndDeletedFalse(normalize(username)).orElse(null);
        if (entity != null) {
            bumpTokenVersion(entity);
            sysUserRepository.save(entity);
        }
    }

    @Transactional
    public void toggle(UserVO.ToggleRequest request) {
        SysUserEntity entity = requireExisting(request.getId());
        boolean enable = Boolean.TRUE.equals(request.getEnabled());
        if (!enable) {
            if (Boolean.TRUE.equals(entity.getBuiltin())) {
                throw new IllegalArgumentException("初始管理员不能停用");
            }
            if (entity.getUsername().equalsIgnoreCase(UserContext.getUsername())) {
                throw new IllegalArgumentException("不能停用自己的账号");
            }
            if (SysUserEntity.STATUS_ENABLED.equals(entity.getStatus())
                    && isAdminRole(entity.getRoleId()) && countOtherEnabledAdmins(entity.getId()) == 0) {
                throw new IllegalArgumentException("至少需要保留一个可用的管理员");
            }
        }
        entity.setStatus(enable ? SysUserEntity.STATUS_ENABLED : SysUserEntity.STATUS_DISABLED);
        if (!enable) {
            bumpTokenVersion(entity);
        }
        sysUserRepository.save(entity);
        log.info("{}用户: username={}", enable ? "启用" : "停用", entity.getUsername());
    }

    @Transactional
    public void delete(Long id) {
        SysUserEntity entity = requireExisting(id);
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            throw new IllegalArgumentException("初始管理员不能删除");
        }
        if (entity.getUsername().equalsIgnoreCase(UserContext.getUsername())) {
            throw new IllegalArgumentException("不能删除自己的账号");
        }
        if (SysUserEntity.STATUS_ENABLED.equals(entity.getStatus())
                && isAdminRole(entity.getRoleId()) && countOtherEnabledAdmins(entity.getId()) == 0) {
            throw new IllegalArgumentException("至少需要保留一个可用的管理员");
        }
        entity.setDeleted(true);
        entity.setStatus(SysUserEntity.STATUS_DISABLED);
        bumpTokenVersion(entity);
        sysUserRepository.save(entity);
        log.info("删除用户（软删除）: username={}", entity.getUsername());
    }

    /**
     * 供自动化等后台任务按 owner 解析执行身份
     */
    @Transactional(readOnly = true)
    public UserWithRole findActiveByUsername(String username) {
        return findActive(username);
    }

    private void bumpTokenVersion(SysUserEntity entity) {
        long current = entity.getTokenVersion() == null ? 0L : entity.getTokenVersion();
        entity.setTokenVersion(current + 1);
    }

    private SysUserEntity requireExisting(Long id) {
        return sysUserRepository.findById(id)
                .filter(user -> !Boolean.TRUE.equals(user.getDeleted()))
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
    }

    private long countOtherEnabledAdmins(Long excludeUserId) {
        SysRoleEntity adminRole = sysRoleService.getByCode(SysRoleEntity.CODE_ADMIN);
        if (adminRole == null) {
            return 0;
        }
        return sysUserRepository.findAll().stream()
                .filter(user -> !Boolean.TRUE.equals(user.getDeleted()))
                .filter(user -> SysUserEntity.STATUS_ENABLED.equals(user.getStatus()))
                .filter(user -> adminRole.getId().equals(user.getRoleId()))
                .filter(user -> !user.getId().equals(excludeUserId))
                .count();
    }

    private boolean isAdminRole(Long roleId) {
        SysRoleEntity role = sysRoleService.get(roleId);
        return role != null && SysRoleEntity.CODE_ADMIN.equals(role.getCode());
    }

    private String resolveDisplayName(String displayName, String username) {
        return StrUtil.isBlank(displayName) ? username : displayName.trim();
    }

    /**
     * 用户名统一小写存储，实现大小写不敏感唯一
     */
    public static String normalize(String username) {
        return username == null ? null : username.trim().toLowerCase(Locale.ROOT);
    }

    private void validateUsername(String username) {
        if (StrUtil.isBlank(username)) {
            throw new IllegalArgumentException("用户名不能为空");
        }
        if (username.length() < 3 || username.length() > 64) {
            throw new IllegalArgumentException("用户名长度需为 3-64 位");
        }
        if (RESERVED_SYSTEM.equals(username)) {
            throw new IllegalArgumentException("用户名 system 为系统保留");
        }
    }

    private String dummyHash() {
        if (dummyHash == null) {
            synchronized (this) {
                if (dummyHash == null) {
                    dummyHash = passwordEncoder.encode("timing-protection-dummy");
                }
            }
        }
        return dummyHash;
    }
}
