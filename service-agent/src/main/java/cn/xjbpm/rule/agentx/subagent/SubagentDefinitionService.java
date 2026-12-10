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
package cn.xjbpm.rule.agentx.subagent;

import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.SubagentDefinitionRepository;
import cn.xjbpm.rule.repository.entity.SubagentDefinitionEntity;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.SubagentVO;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 子智能体定义管理服务。
 * <p>
 * 保存校验的硬规则与计划一致：{@code toolScope} 必须显式选择且至少 1 个工具（插件能力以
 * 其注册工具名进入同一清单），委派/交互/计划/待办/定时类工具不可选；未知工具名保留，
 * 插件临时停用或下线不阻塞保存，运行时与真实工具集取交集兜底。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubagentDefinitionService {

    private static final Pattern AGENT_KEY = Pattern.compile("^[a-z0-9-]{1,64}$");
    private static final Set<String> RESERVED_KEYS = Set.of(SubagentDefinitionEntity.KEY_GENERAL_PURPOSE);
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;
    private static final int MIN_TURNS = 1;
    private static final int MAX_TURNS = 20;

    private final SubagentDefinitionRepository repository;
    private final SubagentSeed seed;

    public Page<SubagentDefinitionEntity> findPage(SubagentVO.ListItem query, Pageable pageable) {
        Specification<SubagentDefinitionEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getKeyword())) {
                    String keyword = "%" + query.getKeyword().trim() + "%";
                    predicates.add(cb.or(
                            cb.like(FieldUtil.field(root, SubagentDefinitionEntity::getAgentKey), keyword),
                            cb.like(FieldUtil.field(root, SubagentDefinitionEntity::getName), keyword),
                            cb.like(FieldUtil.field(root, SubagentDefinitionEntity::getDescription), keyword)));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SubagentDefinitionEntity::getEnabled), query.getEnabled()));
                }
                if (Objects.nonNull(query.getBuiltin())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SubagentDefinitionEntity::getBuiltin), query.getBuiltin()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return repository.findAll(specification, withDefaultSort(pageable));
    }

    /** 每轮构建声明时读取启用定义 */
    public List<SubagentDefinitionEntity> listEnabled() {
        return repository.findByEnabledTrueOrderBySortOrderAscIdAsc();
    }

    public SubagentVO.Detail detail(Long id) {
        return toDetail(require(id));
    }

    public Long save(SubagentVO.Save request) {
        if (request == null) {
            throw new IllegalArgumentException("请求不能为空");
        }
        String name = requireText(request.getName(), Messages.NAME_REQUIRED, MAX_NAME_LENGTH, Messages.NAME_TOO_LONG);
        String description = requireText(request.getDescription(),
                "说明不能为空：父代理依赖这句话判断何时委派", MAX_DESCRIPTION_LENGTH, "说明过长");
        String body = requireText(request.getBody(), "系统提示词不能为空", 0, null);
        List<String> tools = normalizeToolScope(request.getToolScope());
        int maxTurns = normalizeMaxTurns(request.getMaxTurns());

        SubagentDefinitionEntity entity;
        boolean creating = request.getId() == null;
        if (creating) {
            String agentKey = requireAgentKey(request.getAgentKey());
            repository.findByAgentKey(agentKey).ifPresent(existing -> {
                throw new IllegalArgumentException("标识已存在: " + agentKey);
            });
            entity = new SubagentDefinitionEntity();
            entity.setAgentKey(agentKey);
            entity.setBuiltin(false);
        } else {
            entity = require(request.getId());
        }

        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            // 内置定义的标识、名称、写权限与轮次由代码基线维护
            entity.setDescription(description);
            entity.setBody(body);
            entity.setToolScope(joinTools(tools));
            entity.setEnabled(request.getEnabled() == null ? entity.getEnabled() : request.getEnabled());
            entity.setSortOrder(request.getSortOrder() == null ? entity.getSortOrder() : request.getSortOrder());
            repository.save(entity);
            log.info("更新内置子智能体: id={}, key={}, tools={}", entity.getId(), entity.getAgentKey(), tools.size());
            return entity.getId();
        }

        entity.setName(name);
        entity.setDescription(description);
        entity.setBody(body);
        entity.setToolScope(joinTools(tools));
        entity.setAllowWrite(Boolean.TRUE.equals(request.getAllowWrite()));
        entity.setMaxTurns(maxTurns);
        entity.setEnabled(request.getEnabled() == null ? true : request.getEnabled());
        entity.setSortOrder(request.getSortOrder() == null ? 0 : request.getSortOrder());
        repository.save(entity);
        log.info("保存子智能体: id={}, key={}, tools={}, allowWrite={}, maxTurns={}",
                entity.getId(), entity.getAgentKey(), tools.size(), entity.getAllowWrite(), entity.getMaxTurns());
        return entity.getId();
    }

    public void delete(Long id) {
        SubagentDefinitionEntity entity = require(id);
        if (Boolean.TRUE.equals(entity.getBuiltin())) {
            throw new IllegalArgumentException("系统内置智能体不可删除，可停用或重置默认");
        }
        repository.deleteById(id);
        log.info("删除子智能体: id={}, key={}", id, entity.getAgentKey());
    }

    public void toggle(Long id, Boolean enabled) {
        SubagentDefinitionEntity entity = require(id);
        entity.setEnabled(enabled);
        repository.save(entity);
        log.info("切换子智能体状态: id={}, key={}, enabled={}", id, entity.getAgentKey(), enabled);
    }

    /** 内置定义恢复代码基线；保留 id 与启停状态 */
    public SubagentVO.Detail reset(Long id) {
        SubagentDefinitionEntity entity = require(id);
        SubagentSeed.Seed baseline = seed.find(entity.getAgentKey());
        if (baseline == null) {
            throw new IllegalArgumentException("仅系统内置智能体可重置默认: " + entity.getAgentKey());
        }
        entity.setName(baseline.name());
        entity.setDescription(baseline.description());
        entity.setBody(baseline.body());
        entity.setToolScope(joinTools(baseline.toolScope()));
        entity.setAllowWrite(baseline.allowWrite());
        entity.setMaxTurns(baseline.maxTurns());
        entity.setSortOrder(baseline.sortOrder());
        repository.save(entity);
        log.info("重置子智能体为系统默认: id={}, key={}", id, entity.getAgentKey());
        return toDetail(entity);
    }

    public SubagentDefinitionEntity require(Long id) {
        return id == null ? null : repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("子智能体不存在: " + id));
    }

    private SubagentVO.Detail toDetail(SubagentDefinitionEntity entity) {
        SubagentVO.Detail detail = new SubagentVO.Detail();
        detail.setId(entity.getId());
        detail.setAgentKey(entity.getAgentKey());
        detail.setName(entity.getName());
        detail.setDescription(entity.getDescription());
        detail.setBody(entity.getBody());
        detail.setToolScope(parseTools(entity.getToolScope()));
        detail.setAllowWrite(entity.getAllowWrite());
        detail.setMaxTurns(entity.getMaxTurns());
        detail.setEnabled(entity.getEnabled());
        detail.setBuiltin(entity.getBuiltin());
        detail.setSortOrder(entity.getSortOrder());
        detail.setCreateTime(entity.getCreateTime());
        detail.setUpdateTime(entity.getUpdateTime());
        return detail;
    }

    private Pageable withDefaultSort(Pageable pageable) {
        if (pageable.getSort().isSorted()) {
            return pageable;
        }
        Sort sort = Sort.by(Sort.Order.desc("builtin"), Sort.Order.asc("sortOrder"), Sort.Order.desc("id"));
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
    }

    private String requireAgentKey(String raw) {
        String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!AGENT_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("标识只能包含小写字母、数字和短横线，长度 1-64");
        }
        if (RESERVED_KEYS.contains(key)) {
            throw new IllegalArgumentException("标识为系统保留: " + key);
        }
        return key;
    }

    private String requireText(String raw, String blankMessage, int maxLength, String tooLongMessage) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(blankMessage);
        }
        if (maxLength > 0 && text.length() > maxLength) {
            throw new IllegalArgumentException(tooLongMessage == null ? blankMessage : tooLongMessage);
        }
        return text;
    }

    private int normalizeMaxTurns(Integer raw) {
        int turns = raw == null ? 8 : raw;
        if (turns < MIN_TURNS || turns > MAX_TURNS) {
            throw new IllegalArgumentException("最大轮次必须在 " + MIN_TURNS + "-" + MAX_TURNS + " 之间");
        }
        return turns;
    }

    /**
     * 工具范围：去空、去重、拒绝排除项；至少 1 个。未知工具名保留（运行期取交集）。
     */
    static List<String> normalizeToolScope(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("请至少选择 1 个可操作的工具或插件");
        }
        LinkedHashSet<String> tools = new LinkedHashSet<>();
        List<String> excluded = new ArrayList<>();
        for (String value : raw) {
            if (!StringUtils.hasText(value)) {
                continue;
            }
            String name = value.trim();
            if (SubagentToolPolicy.excluded(name)) {
                excluded.add(name);
                continue;
            }
            tools.add(name);
        }
        if (!excluded.isEmpty()) {
            throw new IllegalArgumentException("以下工具不能授予子智能体（委派/交互/计划/待办/定时）: "
                    + excluded.stream().distinct().collect(Collectors.joining(", ")));
        }
        if (tools.isEmpty()) {
            throw new IllegalArgumentException("请至少选择 1 个可操作的工具或插件");
        }
        return List.copyOf(tools);
    }

    /** 数据库列是逗号分隔文本；工具名不含逗号。 */
    public static String joinTools(List<String> tools) {
        return tools == null ? "" : String.join(",", tools);
    }

    public static List<String> parseTools(String raw) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        return java.util.Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .distinct()
                .collect(Collectors.toList());
    }

    public static int toolCount(String raw) {
        return parseTools(raw).size();
    }
}
