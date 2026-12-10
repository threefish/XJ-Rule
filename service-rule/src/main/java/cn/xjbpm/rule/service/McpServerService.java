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

import cn.xjbpm.rule.common.utils.LogMaskUtils;
import cn.xjbpm.rule.repository.McpServerRepository;
import cn.xjbpm.rule.repository.entity.McpServerEntity;
import cn.xjbpm.rule.security.EgressPolicy;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.McpServerVO;
import jakarta.persistence.criteria.Predicate;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 外部 MCP 服务器管理服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class McpServerService {

    private final McpServerRepository mcpServerRepository;
    private final McpClientManager mcpClientManager;
    private final EgressPolicy egressPolicy;

    public Page<McpServerEntity> findPage(McpServerVO.ListItem query, Pageable pageable) {
        Specification<McpServerEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, McpServerEntity::getName), "%" + query.getName() + "%"));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, McpServerEntity::getEnabled), query.getEnabled()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return mcpServerRepository.findAll(specification, pageable);
    }

    public McpServerVO.Detail detail(Long id) {
        McpServerEntity entity = mcpServerRepository.findById(id).orElse(null);
        return McpServerVO.Detail.fromEntity(entity);
    }

    public Long save(McpServerVO.Save request) {
        egressPolicy.checkMcp(request.getUrl());
        McpServerEntity entity;
        if (request.getId() != null) {
            entity = mcpServerRepository.findById(request.getId()).orElse(new McpServerEntity());
            // 如果修改了配置，需要重连
            mcpClientManager.disconnect(entity.getId());
        } else {
            entity = new McpServerEntity();
        }
        entity.setName(request.getName());
        entity.setServerKey(request.getServerKey());
        entity.setDescription(request.getDescription());
        entity.setUrl(request.getUrl());
        entity.setTransportType(request.getTransportType() != null ? request.getTransportType() : "STREAMABLE_HTTP");
        entity.setAuthType(request.getAuthType() != null ? request.getAuthType() : "NONE");
        entity.setAuthConfig(request.getAuthConfig());
        entity.setHeaders(request.getHeaders());
        entity.setEnabled(request.getEnabled() != null ? request.getEnabled() : true);
        entity.setToolFilter(request.getToolFilter());
        entity.setTimeoutSeconds(request.getTimeoutSeconds() != null ? request.getTimeoutSeconds() : 30);
        entity.setSortOrder(request.getSortOrder() != null ? request.getSortOrder() : 0);
        entity.setStatus("UNKNOWN");
        entity.setLastError(null);
        mcpServerRepository.save(entity);
        log.info("保存 MCP 服务器配置: id={}, key={}, name={}, url={}", entity.getId(), entity.getServerKey(), entity.getName(),
                LogMaskUtils.maskUrl(entity.getUrl()));

        // 如果启用，尝试连接
        if (Boolean.TRUE.equals(entity.getEnabled())) {
            try {
                mcpClientManager.connect(entity);
            } catch (Exception e) {
                log.warn("连接 MCP 服务器失败: {} ({})", entity.getName(), LogMaskUtils.maskUrl(entity.getUrl()), e);
            }
        }

        return entity.getId();
    }

    public void delete(Long id) {
        mcpClientManager.disconnect(id);
        mcpServerRepository.deleteById(id);
        log.info("删除 MCP 服务器: id={}", id);
    }

    public void toggle(Long id, Boolean enabled) {
        mcpServerRepository.findById(id).ifPresent(entity -> {
            entity.setEnabled(enabled);
            if (Boolean.TRUE.equals(enabled)) {
                try {
                    mcpClientManager.connect(entity);
                } catch (Exception e) {
                    log.warn("连接 MCP 服务器失败: {}", entity.getName(), e);
                }
            } else {
                mcpClientManager.disconnect(id);
                entity.setStatus("UNKNOWN");
                entity.setLastError(null);
            }
            mcpServerRepository.save(entity);
            log.info("切换 MCP 服务器状态: id={}, enabled={}", id, enabled);
        });
    }

    public McpServerVO.TestResult testConnection(Long id) {
        McpServerEntity entity = mcpServerRepository.findById(id).orElse(null);
        if (entity == null) {
            McpServerVO.TestResult result = new McpServerVO.TestResult();
            result.setSuccess(false);
            result.setMessage("服务器不存在");
            return result;
        }
        return mcpClientManager.testConnection(entity);
    }

    public McpServerVO.TestResult testConnectionFromSave(McpServerVO.Save request) {
        McpServerEntity entity = new McpServerEntity();
        entity.setName(request.getName());
        entity.setServerKey(request.getServerKey());
        entity.setUrl(request.getUrl());
        entity.setTransportType(request.getTransportType());
        entity.setAuthType(request.getAuthType());
        entity.setAuthConfig(request.getAuthConfig());
        entity.setHeaders(request.getHeaders());
        entity.setTimeoutSeconds(request.getTimeoutSeconds());
        return mcpClientManager.testConnection(entity);
    }

    public List<McpServerVO.TestResult.ToolInfo> syncTools(Long id) {
        List<McpClientManager.ExternalToolInfo> tools = mcpClientManager.discoverTools(id);
        return tools.stream().map(t -> {
            McpServerVO.TestResult.ToolInfo info = new McpServerVO.TestResult.ToolInfo();
            info.setName(t.name);
            info.setDescription(t.description);
            return info;
        }).toList();
    }
}
