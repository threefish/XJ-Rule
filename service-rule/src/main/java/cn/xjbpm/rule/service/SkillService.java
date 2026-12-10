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

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.repository.SkillRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SkillEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.SkillVO;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 技能服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class SkillService {

    /**
     * 与 AgentXSkillBridge 的目录名约束一致，否则技能无法镜像出文件供对话加载
     */
    private static final Pattern SKILL_KEY_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$");

    private final SkillRepository skillRepository;
    private final SysUserRepository sysUserRepository;
    private final BuiltinSkillLoader builtinSkillLoader;

    public Page<SkillEntity> findPage(SkillVO.ListItem query, Pageable pageable) {
        Specification<SkillEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, SkillEntity::getName), "%" + query.getName() + "%"));
                }
                if (StringUtils.hasText(query.getCategory())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SkillEntity::getCategory), query.getCategory()));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SkillEntity::getEnabled), query.getEnabled()));
                }
                if (StringUtils.hasText(query.getOwnerId())) {
                    predicates.add(ownerKeywordPredicate(root, cb, query.getOwnerId().trim()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return skillRepository.findAll(specification, pageable);
    }

    /**
     * 个人技能分页：归属强制为当前用户，且不包含系统内置技能
     */
    public Page<SkillEntity> findOwnedPage(String owner, SkillVO.ListItem query, Pageable pageable) {
        Specification<SkillEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(FieldUtil.field(root, SkillEntity::getOwnerId), owner));
            predicates.add(cb.isFalse(FieldUtil.field(root, SkillEntity::getBuiltin)));
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, SkillEntity::getName), "%" + query.getName() + "%"));
                }
                if (StringUtils.hasText(query.getCategory())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SkillEntity::getCategory), query.getCategory()));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SkillEntity::getEnabled), query.getEnabled()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return skillRepository.findAll(specification, pageable);
    }

    /**
     * 按用户名或显示名匹配归属；显示名需要先解析成用户名，已删除用户仍可用用户名模糊匹配
     */
    private Predicate ownerKeywordPredicate(Root<SkillEntity> root,
                                            CriteriaBuilder cb, String keyword) {
        Expression<String> ownerPath = FieldUtil.field(root, SkillEntity::getOwnerId);
        List<String> matched = sysUserRepository
                .findByUsernameContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(keyword, keyword).stream()
                .map(SysUserEntity::getUsername)
                .toList();
        Predicate like = cb.like(ownerPath, "%" + keyword + "%");
        return matched.isEmpty() ? like : cb.or(like, ownerPath.in(matched));
    }

    /**
     * 管理页列表补归属显示名；内置技能没有归属，保持空
     */
    public void fillOwnerDisplayNames(List<SkillVO.ListItem> items) {
        Set<String> usernames = items.stream()
                .map(SkillVO.ListItem::getOwnerId)
                .filter(Objects::nonNull)
                .filter(name -> !name.isBlank())
                .collect(Collectors.toSet());
        if (usernames.isEmpty()) {
            return;
        }
        Map<String, String> nameByUsername = sysUserRepository.findByUsernameIn(usernames).stream()
                .collect(Collectors.toMap(SysUserEntity::getUsername,
                        user -> (user.getDisplayName() == null || user.getDisplayName().isBlank())
                                ? user.getUsername() : user.getDisplayName(),
                        (a, b) -> a));
        items.forEach(item -> {
            String ownerId = item.getOwnerId();
            if (ownerId != null) {
                item.setOwnerDisplayName(nameByUsername.getOrDefault(ownerId, ownerId));
            }
        });
    }

    public List<SkillEntity> listEnabled() {
        return skillRepository.findByEnabledTrueOrderBySortOrderAscIdAsc();
    }

    /**
     * 当前用户可见的启用技能（内置 + 本人创建），供对话技能选择器使用
     */
    public List<SkillEntity> listVisibleEnabled() {
        String owner = UserContext.getUsername();
        if (owner == null || owner.isBlank()) {
            return skillRepository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc();
        }
        return skillRepository.findVisibleEnabled(owner);
    }

    /**
     * 系统内置且启用的技能，全文注入提示词
     */
    public List<SkillEntity> listBuiltinEnabled() {
        return skillRepository.findByEnabledTrueAndBuiltinTrueOrderBySortOrderAscIdAsc();
    }

    /**
     * 当前用户创建的非内置技能，用于提示词中的技能索引（管理员也不跨用户读取）
     */
    public List<SkillEntity> listSelectableEnabled() {
        String owner = UserContext.getUsername();
        if (owner == null || owner.isBlank()) {
            return List.of();
        }
        return skillRepository.findByEnabledTrueAndBuiltinFalseAndOwnerIdOrderBySortOrderAscIdAsc(owner);
    }

    public SkillEntity get(Long id) {
        return id == null ? null : skillRepository.findById(id).orElse(null);
    }

    public SkillVO.Detail detail(Long id) {
        return SkillVO.Detail.fromEntity(requireVisible(id));
    }

    public Long save(SkillVO.Save request) {
        if (!StringUtils.hasText(request.getDescription())) {
            throw new IllegalArgumentException("技能说明(description)不能为空：请用一句话说明什么情况下应该使用该技能");
        }
        String skillKey = request.getSkillKey();
        if (skillKey == null || !SKILL_KEY_PATTERN.matcher(skillKey).matches()) {
            throw new IllegalArgumentException("技能标识仅支持字母、数字、点、下划线、短横线，且以字母或数字开头，最长 64 位");
        }
        List<String> findings = SkillSafetyScanner.scan(request.getContent());
        if (!findings.isEmpty()) {
            log.warn("技能内容命中安全风险: key={}, name={}, findings={}",
                    request.getSkillKey(), request.getName(), findings);
        }
        SkillEntity entity;
        if (request.getId() != null) {
            entity = requireWritable(request.getId());
        } else {
            entity = new SkillEntity();
        }
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            // 内置技能的标识、名称与启停由代码基线维护，只允许改说明与正文
            entity.setDescription(request.getDescription());
            entity.setContent(request.getContent());
            entity.setEnabled(true);
            skillRepository.save(entity);
            log.info("更新内置技能: id={}, key={}", entity.getId(), entity.getSkillKey());
            return entity.getId();
        }
        SkillEntity sameKey = skillRepository.findBySkillKey(skillKey).orElse(null);
        if (sameKey != null && !Objects.equals(sameKey.getId(), entity.getId())) {
            throw new IllegalArgumentException("技能标识已被占用: " + skillKey);
        }
        if (entity.getId() == null) {
            // 新建技能写入创建者，之后不随编辑改变
            entity.setOwnerId(UserContext.stamp());
        }
        entity.setSkillKey(skillKey);
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setContent(request.getContent());
        entity.setIcon(request.getIcon());
        entity.setCategory(request.getCategory());
        entity.setSortOrder(request.getSortOrder() != null ? request.getSortOrder() : 0);
        entity.setEnabled(request.getEnabled() != null ? request.getEnabled() : true);
        skillRepository.save(entity);
        log.info("保存技能: id={}, key={}, name={}", entity.getId(), entity.getSkillKey(), entity.getName());
        return entity.getId();
    }

    /**
     * 重置为代码基线内容：内置技能与由基线播种的可选技能都可重置
     */
    public SkillVO.Detail resetBuiltin(Long id) {
        SkillEntity entity = requireWritable(id);
        BuiltinSkillLoader.BuiltinSkill def = builtinSkillLoader.load(entity.getSkillKey());
        if (def == null) {
            throw new IllegalArgumentException("仅系统内置或有系统默认内容的技能可重置为默认: " + entity.getSkillKey());
        }
        entity.setName(def.name());
        entity.setDescription(def.description());
        entity.setCategory(def.category());
        entity.setContent(def.content());
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            entity.setEnabled(true);
        }
        skillRepository.save(entity);
        log.info("重置技能为系统默认: id={}, key={}, builtin={}", id, entity.getSkillKey(), entity.getBuiltin());
        return SkillVO.Detail.fromEntity(entity);
    }

    /**
     * 有系统默认内容的技能标识，管理页据此决定「重置为默认」是否可用
     */
    public Set<String> baselineKeys() {
        return builtinSkillLoader.loadAll().keySet();
    }

    public void delete(Long id) {
        SkillEntity entity = requireWritable(id);
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            throw new IllegalArgumentException("系统内置技能不可删除");
        }
        skillRepository.deleteById(id);
        log.info("删除技能: id={}", id);
    }

    public void toggle(Long id, Boolean enabled) {
        SkillEntity entity = requireWritable(id);
        if (Boolean.TRUE.equals(entity.getBuiltin()) && Boolean.FALSE.equals(enabled)) {
            throw new IllegalArgumentException("系统内置技能不可禁用");
        }
        entity.setEnabled(enabled);
        skillRepository.save(entity);
        log.info("切换技能状态: id={}, enabled={}", id, enabled);
    }

    /**
     * 详情可见性：内置技能对所有登录用户可见，自建技能仅本人（管理员放行）
     */
    private SkillEntity requireVisible(Long id) {
        SkillEntity entity = id == null ? null : skillRepository.findById(id).orElse(null);
        if (entity == null) {
            throw NotFoundException.of("技能");
        }
        if (Boolean.TRUE.equals(entity.getBuiltin()) || UserContext.canAccessOwner(entity.getOwnerId())) {
            return entity;
        }
        throw NotFoundException.of("技能");
    }

    /**
     * 可修改性：内置技能仅管理员可改，自建技能仅本人（管理员放行）
     */
    private SkillEntity requireWritable(Long id) {
        SkillEntity entity = id == null ? null : skillRepository.findById(id).orElse(null);
        if (entity == null) {
            throw NotFoundException.of("技能");
        }
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            if (UserContext.isAdmin()) {
                return entity;
            }
            throw NotFoundException.of("技能");
        }
        if (UserContext.canAccessOwner(entity.getOwnerId())) {
            return entity;
        }
        throw NotFoundException.of("技能");
    }

    public List<SkillEntity> findByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return skillRepository.findAllById(ids);
    }

    /**
     * 会话勾选技能的过滤：只保留内置或当前用户创建的，他人的技能静默丢弃
     */
    public List<SkillEntity> findOwnedOrBuiltinByIds(List<Long> ids, String owner) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        if (owner == null || owner.isBlank()) {
            return skillRepository.findOwnedOrBuiltinByIds(ids, "");
        }
        return skillRepository.findOwnedOrBuiltinByIds(ids, owner);
    }

    public List<String> listCategories() {
        return skillRepository.findAll().stream()
                .map(SkillEntity::getCategory)
                .filter(StringUtils::hasText)
                .distinct()
                .sorted()
                .toList();
    }
}
