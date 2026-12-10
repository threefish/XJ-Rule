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

import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.MainAgentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.MainAgentDefinitionEntity;
import cn.xjbpm.rule.vo.MainAgentVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 主智能体配置管理服务。
 * <p>
 * 支持维护多个主智能体，由对话页按会话选择；对话侧每轮按会话绑定的 id 重新读取，
 * 保存或切换后下一轮自动生效。会话未绑定或绑定的智能体已删除、禁用时回退到默认主智能体。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MainAgentDefinitionService {

    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_IDENTITY_LENGTH = 4000;
    private static final int MAX_SECTION_LENGTH = 20000;

    private final MainAgentDefinitionRepository repository;
    private final MainAgentSeed seed;

    /** 未绑定主智能体的会话使用默认主智能体 */
    public MainAgentProfile profile() {
        return profile(null);
    }

    /**
     * 按会话绑定的主智能体读取提示词区段；读取失败退回系统基线，避免阻塞对话。
     * <p>
     * 绑定的智能体被删除或禁用时回退到默认主智能体，保证历史会话继续可用。
     */
    public MainAgentProfile profile(Long mainAgentId) {
        return resolve(mainAgentId).profile();
    }

    /**
     * 解析本轮实际生效的主智能体身份与配置，供提示词构建和统计归因共用一次解析结果。
     * <p>
     * 回退到代码基线时 {@code id} 为空、{@code fallback=true}，统计侧不得伪造数据库 ID。
     */
    public Resolved resolve(Long mainAgentId) {
        try {
            MainAgentDefinitionEntity entity = null;
            if (mainAgentId != null) {
                entity = repository.findById(mainAgentId)
                        .filter(item -> Boolean.TRUE.equals(item.getEnabled()))
                        .orElse(null);
            }
            if (entity == null) {
                entity = repository.findFirstByEnabledTrueOrderByBuiltinDescIdAsc()
                        .or(() -> repository.findFirstByBuiltinTrueOrderByIdAsc())
                        .orElse(null);
            }
            if (entity == null) {
                MainAgentSeed.Seed baseline = seed.defaults();
                return new Resolved(null, baseline.name(), true, baseline.toProfile().normalized());
            }
            String name = entity.getName();
            if (name == null || name.isBlank()) {
                name = seed.defaults().name();
            }
            return new Resolved(entity.getId(), name, false, toProfile(entity).normalized());
        } catch (Exception e) {
            log.warn("主智能体配置读取失败，本轮使用系统默认: reason={}", e.getMessage());
            return new Resolved(null, MainAgentSeed.DEFAULT_NAME, true, MainAgentProfile.defaults());
        }
    }

    /** 本轮实际生效的主智能体：id 为空表示回退到代码基线 */
    public record Resolved(Long id, String name, boolean fallback, MainAgentProfile profile) {
    }

    public List<MainAgentVO.ListItem> list() {
        return repository.findAllByOrderByBuiltinDescIdAsc().stream().map(this::toListItem).toList();
    }

    /** 对话页只展示启用中的主智能体 */
    public List<MainAgentVO.ListItem> enabledList() {
        return list().stream().filter(item -> Boolean.TRUE.equals(item.getEnabled())).toList();
    }

    public MainAgentVO.Detail detail(Long id) {
        if (id == null) {
            return toDetail(repository.findFirstByBuiltinTrueOrderByIdAsc()
                    .or(() -> repository.findFirstByOrderByIdAsc())
                    .orElse(null));
        }
        return toDetail(require(id));
    }

    @Transactional(rollbackFor = Exception.class)
    public MainAgentVO.Detail save(MainAgentVO.Save request) {
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String name = requireText(request.getName(), Messages.NAME_REQUIRED, MAX_NAME_LENGTH, Messages.NAME_TOO_LONG);
        String identity = requireText(request.getIdentity(), "身份描述不能为空", MAX_IDENTITY_LENGTH, "身份描述过长");
        String businessRules = requireText(request.getBusinessRules(), "业务规则不能为空",
                MAX_SECTION_LENGTH, "业务规则过长");
        String delegationStrategy = requireText(request.getDelegationStrategy(), "子智能体委派策略不能为空",
                MAX_SECTION_LENGTH, "子智能体委派策略过长");

        MainAgentDefinitionEntity entity;
        if (request.getId() == null) {
            entity = new MainAgentDefinitionEntity();
            entity.setBuiltin(false);
            entity.setEnabled(true);
        } else {
            entity = require(request.getId());
        }
        entity.setName(name);
        entity.setIdentity(identity);
        entity.setBusinessRules(businessRules);
        entity.setDelegationStrategy(delegationStrategy);
        repository.save(entity);
        log.info("保存主智能体配置: id={}, name={}", entity.getId(), name);
        return toDetail(entity);
    }

    /** 内置主智能体恢复代码基线；自定义主智能体没有基线可恢复 */
    @Transactional(rollbackFor = Exception.class)
    public MainAgentVO.Detail reset(Long id) {
        MainAgentDefinitionEntity entity = id == null
                ? repository.findFirstByBuiltinTrueOrderByIdAsc()
                .orElseThrow(() -> new IllegalArgumentException("系统内置主智能体不存在"))
                : repository.findById(id)
                .filter(item -> Boolean.TRUE.equals(item.getBuiltin()))
                .orElseThrow(() -> new IllegalArgumentException("仅系统内置主智能体可重置"));
        MainAgentSeed.Seed baseline = seed.defaults();
        entity.setName(baseline.name());
        entity.setIdentity(baseline.identity());
        entity.setBusinessRules(baseline.businessRules());
        entity.setDelegationStrategy(baseline.delegationStrategy());
        repository.save(entity);
        log.info("重置主智能体配置为系统默认: id={}", entity.getId());
        return toDetail(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public MainAgentVO.Detail toggle(Long id, boolean enabled) {
        MainAgentDefinitionEntity entity = require(id);
        entity.setEnabled(enabled);
        repository.save(entity);
        log.info("{}主智能体: id={}, name={}", enabled ? "启用" : "禁用", entity.getId(), entity.getName());
        return toDetail(entity);
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        MainAgentDefinitionEntity entity = require(id);
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            throw new IllegalArgumentException("系统内置主智能体不可删除");
        }
        repository.delete(entity);
        log.info("删除主智能体: id={}, name={}", id, entity.getName());
    }

    /** 校验主智能体存在且启用，用于会话创建与切换。 */
    public MainAgentVO.ListItem requireSelectable(Long id) {
        MainAgentDefinitionEntity entity = repository.findById(id)
                .filter(item -> Boolean.TRUE.equals(item.getEnabled()))
                .orElseThrow(() -> new IllegalArgumentException("主智能体不存在或已禁用"));
        return toListItem(entity);
    }

    private MainAgentDefinitionEntity require(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("主智能体 ID 不能为空");
        }
        return repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("主智能体不存在"));
    }

    private MainAgentProfile toProfile(MainAgentDefinitionEntity entity) {
        return new MainAgentProfile(entity.getIdentity(), entity.getBusinessRules(), entity.getDelegationStrategy());
    }

    private MainAgentVO.Detail toDetail(MainAgentDefinitionEntity entity) {
        MainAgentVO.Detail detail = new MainAgentVO.Detail();
        if (entity == null) {
            MainAgentSeed.Seed baseline = seed.defaults();
            detail.setName(baseline.name());
            detail.setIdentity(baseline.identity());
            detail.setBusinessRules(baseline.businessRules());
            detail.setDelegationStrategy(baseline.delegationStrategy());
            detail.setBuiltin(true);
            detail.setEnabled(true);
            return detail;
        }
        detail.setId(entity.getId());
        detail.setName(entity.getName());
        detail.setIdentity(entity.getIdentity());
        detail.setBusinessRules(entity.getBusinessRules());
        detail.setDelegationStrategy(entity.getDelegationStrategy());
        detail.setBuiltin(Boolean.TRUE.equals(entity.getBuiltin()));
        detail.setEnabled(!Boolean.FALSE.equals(entity.getEnabled()));
        detail.setCreateTime(entity.getCreateTime());
        detail.setUpdateTime(entity.getUpdateTime());
        return detail;
    }

    private MainAgentVO.ListItem toListItem(MainAgentDefinitionEntity entity) {
        MainAgentVO.ListItem item = new MainAgentVO.ListItem();
        item.setId(entity.getId());
        item.setName(entity.getName());
        item.setDescription(entity.getIdentity());
        item.setBuiltin(Boolean.TRUE.equals(entity.getBuiltin()));
        item.setEnabled(!Boolean.FALSE.equals(entity.getEnabled()));
        item.setUpdateTime(entity.getUpdateTime());
        return item;
    }

    private String requireText(String raw, String blankMessage, int maxLength, String tooLongMessage) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(blankMessage);
        }
        if (text.length() > maxLength) {
            throw new IllegalArgumentException(tooLongMessage);
        }
        return text;
    }
}
