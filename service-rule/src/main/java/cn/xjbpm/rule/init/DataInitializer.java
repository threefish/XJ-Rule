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

package cn.xjbpm.rule.init;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.repository.SysRoleRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.service.CryptoService;
import cn.xjbpm.rule.utils.AESCryptoUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 用户体系与归属字段初始化
 * <p>
 * 在 Hibernate DDL 之后执行，幂等：
 * 1. 保证两种固定角色存在；
 * 2. 没有任何管理员时创建 bootstrap 管理员；
 * 3. 回填历史数据的 owner_id。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@Order(1)
@RequiredArgsConstructor
public class DataInitializer implements ApplicationRunner {

    private final SysRoleRepository sysRoleRepository;
    private final SysUserRepository sysUserRepository;
    private final PasswordEncoder passwordEncoder;
    private final RuleServiceProperties properties;
    private final JdbcTemplate jdbcTemplate;
    private final CryptoService cryptoService;

    @Override
    public void run(ApplicationArguments args) {
        SysRoleEntity adminRole = ensureRole(SysRoleEntity.CODE_ADMIN, "管理员",
                "拥有全部功能，可查看和管理所有用户数据");
        ensureRole(SysRoleEntity.CODE_USER, "普通用户",
                "仅可使用智能助手和自动化，数据按用户隔离");
        ensureBootstrapAdmin(adminRole);
        forceChangeForDefaultPassword();
        backfillOwners();
        migrateSiteAccessCodes();
        reconcileAttachmentOwners();
        enforceSiteOwnerNotNull();
        dropLegacyChannelNameIndex();
    }

    /**
     * 既有内置管理员若仍在使用默认口令，标记为首次登录强制改密
     */
    private void forceChangeForDefaultPassword() {
        String defaultPassword = properties.getBootstrapAdminPassword();
        String account = properties.getBootstrapAdminAccount();
        sysUserRepository.findByUsername(account).ifPresent(admin -> {
            if (Boolean.TRUE.equals(admin.getBuiltin())
                    && !Boolean.TRUE.equals(admin.getMustChangePassword())
                    && passwordEncoder.matches(defaultPassword, admin.getPasswordHash())) {
                admin.setMustChangePassword(true);
                sysUserRepository.save(admin);
                log.warn("内置管理员仍使用默认口令，已要求下次登录修改: username={}", account);
            }
        });
    }

    private SysRoleEntity ensureRole(String code, String name, String description) {
        return sysRoleRepository.findByCode(code).orElseGet(() -> {
            SysRoleEntity role = new SysRoleEntity();
            role.setCode(code);
            role.setName(name);
            role.setDescription(description);
            role.setBuiltin(true);
            SysRoleEntity saved = sysRoleRepository.save(role);
            log.info("初始化角色: code={}, name={}", code, name);
            return saved;
        });
    }

    private void ensureBootstrapAdmin(SysRoleEntity adminRole) {
        if (sysUserRepository.countByRoleIdAndDeletedFalse(adminRole.getId()) > 0) {
            return;
        }
        String username = properties.getBootstrapAdminAccount();
        SysUserEntity existing = sysUserRepository.findByUsername(username).orElse(null);
        if (existing != null) {
            // 同名账号被删除或角色不对：恢复为管理员，但不重置其密码
            existing.setRoleId(adminRole.getId());
            existing.setStatus(SysUserEntity.STATUS_ENABLED);
            existing.setBuiltin(true);
            existing.setDeleted(false);
            sysUserRepository.save(existing);
            log.warn("已存在同名用户，已恢复为初始管理员且未重置密码: username={}", username);
            return;
        }
        SysUserEntity admin = new SysUserEntity();
        admin.setUsername(username);
        admin.setPasswordHash(passwordEncoder.encode(properties.getBootstrapAdminPassword()));
        admin.setDisplayName("超级管理员");
        admin.setRoleId(adminRole.getId());
        admin.setStatus(SysUserEntity.STATUS_ENABLED);
        admin.setBuiltin(true);
        admin.setDeleted(false);
        admin.setMustChangePassword(true);
        sysUserRepository.save(admin);
        log.info("初始化管理员完成: username={}", username);
        if ("superadmin".equals(properties.getBootstrapAdminPassword())) {
            log.warn("初始管理员仍使用默认密码，首次登录将被强制修改");
        }
    }

    private void backfillOwners() {
        String owner = properties.getBootstrapAdminAccount();
        int sessions = safeUpdate("回填会话归属",
                "UPDATE rule_flow_task_session SET owner_id = ? WHERE owner_id IS NULL OR owner_id = ''", owner);
        int attachments = safeUpdate("回填附件归属",
                "UPDATE rule_flow_chat_attachment a LEFT JOIN rule_flow_task_session s ON a.session_id = s.session_id "
                        + "SET a.owner_id = COALESCE(s.owner_id, ?) WHERE a.owner_id IS NULL OR a.owner_id = ''", owner);
        int skills = safeUpdate("回填技能归属",
                "UPDATE rule_flow_skill SET owner_id = ? WHERE (builtin = 0 OR builtin IS NULL) "
                        + "AND (owner_id IS NULL OR owner_id = '')", owner);
        int automations = safeUpdate("回填自动化归属",
                "UPDATE rule_flow_automation SET owner_id = ? WHERE owner_id IS NULL OR owner_id = ''", owner);
        int channels = safeUpdate("回填消息通道归属",
                "UPDATE rule_flow_message_channel SET owner_id = ? WHERE owner_id IS NULL OR owner_id = ''", owner);
        // 站点归属优先沿用历史 create_by，取不到再落到初始管理员
        int sites = safeUpdate("回填站点归属",
                "UPDATE rule_flow_site SET owner_id = COALESCE(NULLIF(create_by, ''), ?) "
                        + "WHERE owner_id IS NULL OR owner_id = ''", owner);
        log.info("归属字段回填完成: 会话={}, 附件={}, 技能={}, 自动化={}, 消息通道={}, 站点={}",
                sessions, attachments, skills, automations, channels, sites);
    }

    /**
     * 附件归属以所属会话为准。历史数据可能因工具用当前用户写入而与会话 owner 不一致，
     * 这会让附件在读取侧被判为异常数据（effectiveOwner 返回 null）。
     */
    private void reconcileAttachmentOwners() {
        int fixed = safeUpdate("修正附件归属与会话不一致",
                "UPDATE rule_flow_chat_attachment a JOIN rule_flow_task_session s ON a.session_id = s.session_id "
                        + "SET a.owner_id = s.owner_id "
                        + "WHERE a.owner_id IS NOT NULL AND a.owner_id <> '' "
                        + "AND s.owner_id IS NOT NULL AND s.owner_id <> '' AND a.owner_id <> s.owner_id");
        if (fixed > 0) {
            log.warn("已按会话归属修正 {} 条聊天附件", fixed);
        }
        try {
            Integer orphan = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM rule_flow_chat_attachment a "
                            + "LEFT JOIN rule_flow_task_session s ON a.session_id = s.session_id "
                            + "WHERE a.session_id IS NOT NULL AND a.session_id <> '' AND s.session_id IS NULL",
                    Integer.class);
            if (orphan != null && orphan > 0) {
                log.warn("存在 {} 条找不到会话的聊天附件，请人工确认后归档或清理", orphan);
            }
        } catch (Exception e) {
            log.warn("检查孤立聊天附件失败，跳过: {}", e.getMessage());
        }
    }

    /**
     * 历史站点归属回填后收紧为 NOT NULL。Hibernate 的 update 不会修改既有列约束，
     * 这里仅在 MySQL 上显式 ALTER；仍有空值时保留可空，避免启动失败
     */
    private void enforceSiteOwnerNotNull() {
        try {
            String nullable = jdbcTemplate.queryForObject(
                    "SELECT is_nullable FROM information_schema.columns "
                            + "WHERE table_schema = DATABASE() AND table_name = 'rule_flow_site' "
                            + "AND column_name = 'owner_id'", String.class);
            if (!"YES".equalsIgnoreCase(nullable)) {
                return;
            }
            Integer remaining = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM rule_flow_site WHERE owner_id IS NULL OR owner_id = ''", Integer.class);
            if (remaining != null && remaining > 0) {
                log.warn("站点归属仍有 {} 条为空，跳过 NOT NULL 收紧", remaining);
                return;
            }
            jdbcTemplate.execute("ALTER TABLE rule_flow_site MODIFY COLUMN owner_id VARCHAR(64) NOT NULL");
            log.info("站点归属字段已收紧为 NOT NULL");
        } catch (Exception e) {
            log.warn("收紧站点归属约束失败，跳过: {}", e.getMessage());
        }
    }

    /**
     * 通道名从全局唯一改为 owner 内唯一。Hibernate 的 update 不会删除旧约束，
     * 这里显式移除遗留的单列唯一索引（仅 MySQL）。
     */
    private void dropLegacyChannelNameIndex() {
        try {
            List<String> indexes = jdbcTemplate.queryForList(
                    "SELECT index_name FROM information_schema.statistics "
                            + "WHERE table_schema = DATABASE() AND table_name = 'rule_flow_message_channel' "
                            + "AND non_unique = 0 GROUP BY index_name "
                            + "HAVING COUNT(*) = 1 AND MAX(column_name) = 'name'", String.class);
            for (String index : indexes) {
                jdbcTemplate.execute("ALTER TABLE rule_flow_message_channel DROP INDEX `" + index + "`");
                log.info("已移除消息通道名称的全局唯一索引: {}", index);
            }
        } catch (Exception e) {
            log.warn("检查消息通道唯一索引失败，跳过: {}", e.getMessage());
        }
    }

    /**
     * 访问码改为“哈希校验 + 密文存储”后，历史明文行需要补齐哈希并就地加密。
     * 幂等：已有哈希的行跳过。门禁只认哈希，缺哈希的站点会 fail-closed，所以必须启动时完成。
     */
    private void migrateSiteAccessCodes() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, access_code FROM rule_flow_site "
                            + "WHERE access_code IS NOT NULL AND access_code <> '' "
                            + "AND (access_code_hash IS NULL OR access_code_hash = '')");
            int migrated = 0;
            for (Map<String, Object> row : rows) {
                String stored = String.valueOf(row.get("access_code"));
                String plain = cryptoService.isEnabled() && AESCryptoUtil.isEnvelope(stored)
                        ? cryptoService.decrypt(stored)
                        : stored;
                String hash = SiteEntity.hashAccessCode(plain);
                if (hash == null) {
                    continue;
                }
                jdbcTemplate.update(
                        "UPDATE rule_flow_site SET access_code = ?, access_code_hash = ? WHERE id = ?",
                        cryptoService.encrypt(plain), hash, row.get("id"));
                migrated++;
            }
            if (migrated > 0) {
                log.info("站点访问码已迁移为哈希+密文: {} 条", migrated);
            }
        } catch (Exception e) {
            log.warn("迁移站点访问码失败，跳过: {}", e.getMessage());
        }
    }

    private int safeUpdate(String action, String sql, Object... args) {
        try {
            return jdbcTemplate.update(sql, args);
        } catch (Exception e) {
            log.warn("{}失败，跳过（表可能尚未创建）: {}", action, e.getMessage());
            return 0;
        }
    }
}
