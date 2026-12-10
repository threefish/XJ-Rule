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

import cn.xjbpm.rule.channel.wechat.WeChatBotStatus;
import cn.xjbpm.rule.channel.wecom.WeComAiBotStatus;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.node.enums.TriggerMode;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.CredentialsRepository;
import cn.xjbpm.rule.repository.MessageRouteRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.utils.SubscriptionKeyUtils;
import cn.xjbpm.rule.utils.TransactionOptDelayerHolder;
import cn.xjbpm.rule.vo.ConnectionVO;
import jakarta.persistence.criteria.Predicate;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 长连接服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@Slf4j
@AllArgsConstructor
public class ConnectionService {

    private final ConnectionRepository connectionRepository;
    private final MessageRouteRepository messageRouteRepository;
    private final CredentialsRepository credentialsRepository;
    private final ConnectionRuntimeService connectionRuntimeService;
    private final ConnectionStateService connectionStateService;

    /**
     * 分页查询连接
     */
    public Page<ConnectionVO> findPage(ConnectionVO.PageQuery query, Pageable pageable) {
        Specification<ConnectionEntity> spec = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (StringUtils.hasText(query.getName())) {
                predicates.add(cb.like(root.get("name"), "%" + query.getName() + "%"));
            }
            if (query.getType() != null) {
                predicates.add(cb.equal(root.get("type"), query.getType()));
            }
            if (query.getStatus() != null) {
                predicates.add(cb.equal(root.get("status"), query.getStatus()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        Page<ConnectionEntity> page = connectionRepository.findAll(spec, pageable);
        Set<Long> credentialIds = page.getContent().stream()
                .map(ConnectionEntity::getCredentialId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, String> credentialNames = credentialsRepository.findAllById(credentialIds).stream()
                .collect(Collectors.toMap(CredentialsEntity::getId, CredentialsEntity::getName));
        return page.map(entity -> toVO(entity, credentialNames.get(entity.getCredentialId())));
    }

    /**
     * 连接详情
     */
    public ConnectionVO findById(Long id) {
        ConnectionEntity entity = connectionRepository.findById(id).orElse(null);
        if (entity == null) {
            return null;
        }
        String credentialName = credentialsRepository.findById(entity.getCredentialId())
                .map(CredentialsEntity::getName)
                .orElse(null);
        return toVO(entity, credentialName);
    }

    /**
     * 保存连接（新增或更新）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean save(ConnectionVO vo) {
        Assert.isTrue(SubscriptionKeyUtils.isLongConnection(vo.getType()), "仅支持长连接类型");
        Assert.notNull(vo.getCredentialId(), "请选择凭据");
        validateContent(vo);
        String subscriptionKey = SubscriptionKeyUtils.build(vo.getType(), vo.getCredentialId(), vo.getContent());

        ConnectionEntity entity;
        if (vo.getId() == null) {
            entity = new ConnectionEntity();
        } else {
            entity = connectionRepository.findById(vo.getId()).orElse(null);
            Assert.notNull(entity, "连接不存在");
            Assert.isTrue(!connectionRepository.existsBySubscriptionKeyAndIdNot(subscriptionKey, vo.getId()),
                    "已存在相同凭据与订阅的连接");
        }
        if (vo.getId() == null) {
            Assert.isTrue(connectionRepository.findBySubscriptionKey(subscriptionKey).isEmpty(),
                    "已存在相同凭据与订阅的连接");
        }

        entity.setName(vo.getName());
        entity.setType(vo.getType());
        entity.setCredentialId(vo.getCredentialId());
        entity.setSubscriptionKey(subscriptionKey);
        entity.setContent(vo.getContent());
        if (vo.getStatus() != null) {
            entity.setStatus(vo.getStatus());
        } else if (entity.getStatus() == null) {
            entity.setStatus(TriggerStatus.ENABLED);
        }
        connectionRepository.save(entity);

        final Long connectionId = entity.getId();
        final boolean update = vo.getId() != null;
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> {
            if (update) {
                // reconcile 见到已有连接就直接返回，不先断开的话，改过的凭据或订阅参数
                // 永远不会生效——旧消费者还在用旧密钥跑
                connectionRuntimeService.disconnect(connectionId);
            }
            connectionRuntimeService.reconcile(connectionId);
        });
        return true;
    }

    /**
     * 删除连接（存在路由时拒绝）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean deleteById(Long id) {
        ConnectionEntity entity = connectionRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        long routeCount = messageRouteRepository.countByConnectionId(id);
        if (routeCount > 0) {
            throw new IllegalArgumentException("该连接下存在 " + routeCount + " 条消息路由，请先删除路由");
        }
        connectionRepository.deleteById(id);
        connectionStateService.deleteByConnectionId(id);
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.disconnect(id));
        return true;
    }

    /**
     * 启用连接
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean enable(Long id) {
        ConnectionEntity entity = connectionRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.ENABLED);
        connectionRepository.save(entity);
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.reconcile(id));
        return true;
    }

    /**
     * 禁用连接
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean disable(Long id) {
        ConnectionEntity entity = connectionRepository.findById(id).orElse(null);
        if (entity == null) {
            return false;
        }
        entity.setStatus(TriggerStatus.DISABLED);
        connectionRepository.save(entity);
        TransactionOptDelayerHolder.executeAfterTransactionCommit(() -> connectionRuntimeService.reconcile(id));
        return true;
    }

    /**
     * 连接下拉选项
     */
    public List<ConnectionVO.Option> options() {
        return connectionRepository.findAll().stream()
                .map(ConnectionVO.Option::of)
                .collect(Collectors.toList());
    }

    private void validateContent(ConnectionVO vo) {
        Map<String, Object> config = StringUtils.hasText(vo.getContent())
                ? JsonUtils.json2Obj(vo.getContent(), Map.class)
                : Map.of();
        if (config == null) {
            throw new IllegalArgumentException("订阅参数格式不正确");
        }
        switch (vo.getType()) {
            case RABBIT_MQ:
                requireValue(config, "queueName", "队列名称");
                break;
            case KAFKA:
                requireValue(config, "topic", "Topic");
                requireValue(config, "groupId", "消费组");
                break;
            case MQTT:
                requireValue(config, "topic", "Topic");
                break;
            case ROCKETMQ:
                requireValue(config, "topic", "Topic");
                requireValue(config, "groupId", "消费组");
                break;
            case WECOM_AIBOT:
                // 长连接模式只需要 BotID 与 Secret，两者都属于凭据。content 是明文 LONGTEXT
                // 且会随连接列表返回前端，密钥写进这里等于把 auth_data 的加密与掩码全部作废
                rejectCredentialFieldsInContent(config);
                requireWecomAiBotCredential(vo.getCredentialId());
                break;
            case WECHAT:
                rejectCredentialFieldsInContent(config);
                requireWeChatBotCredential(vo.getCredentialId());
                break;
            default:
                break;
        }
    }

    private static final Set<String> CREDENTIAL_FIELD_NAMES =
            Set.of("botid", "bot_id", "secret", "token", "bottoken", "bot_token",
                    "ilink_bot_id", "ilinkbotid", "ilink_user_id", "ilinkuserid",
                    "appid", "appsecret", "clientid", "clientsecret", "password");

    private void rejectCredentialFieldsInContent(Map<String, Object> config) {
        config.keySet().stream()
                .filter(Objects::nonNull)
                .filter(key -> CREDENTIAL_FIELD_NAMES.contains(key.toLowerCase(Locale.ROOT)))
                .findFirst()
                .ifPresent(key -> {
                    throw new IllegalArgumentException("密钥只能配置在凭据里，订阅参数中不允许出现 " + key);
                });
    }

    private void requireWecomAiBotCredential(Long credentialId) {
        CredentialsEntity credential = credentialsRepository.findById(credentialId).orElse(null);
        Assert.notNull(credential, "请选择凭据");
        Assert.isTrue(CredentialsType.wecom_aibot == credential.getType(),
                "企微智能机器人连接必须使用「企业微信智能机器人」类型的凭据");
        Map<String, Object> authData = StringUtils.hasText(credential.getAuthData())
                ? JsonUtils.json2Obj(credential.getAuthData(), Map.class)
                : Map.of();
        if (authData == null) {
            throw new IllegalArgumentException("凭据内容不能解析，请重新填写 BotID 与密钥");
        }
        requireValue(authData, "botId", "凭据中的 BotID");
        requireValue(authData, "secret", "凭据中的长连接专用密钥");
    }

    private void requireWeChatBotCredential(Long credentialId) {
        CredentialsEntity credential = credentialsRepository.findById(credentialId).orElse(null);
        Assert.notNull(credential, "请选择凭据");
        Assert.isTrue(CredentialsType.wechat_bot == credential.getType(),
                "微信连接必须使用「微信机器人」类型的凭据，请在连接抽屉内扫码创建");
        Map<String, Object> authData = StringUtils.hasText(credential.getAuthData())
                ? JsonUtils.json2Obj(credential.getAuthData(), Map.class)
                : Map.of();
        if (authData == null) {
            throw new IllegalArgumentException("凭据内容不能解析，请重新扫码");
        }
        requireValue(authData, "botToken", "凭据中的机器人令牌");
        requireValue(authData, "baseUrl", "凭据中的接入地址");
    }

    private void requireValue(Map<String, Object> config, String key, String label) {
        Object value = config.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
    }

    private ConnectionVO toVO(ConnectionEntity entity, String credentialName) {
        ConnectionVO vo = ConnectionVO.create(entity);
        vo.setCredentialName(credentialName);
        applyRuntimeStatus(vo, entity);
        vo.setRouteCount(messageRouteRepository.countByConnectionId(entity.getId()));
        return vo;
    }

    private void applyRuntimeStatus(ConnectionVO vo, ConnectionEntity entity) {
        if (entity.getType() == TriggerMode.WECOM_AIBOT) {
            applyWecomAiBotStatus(vo, entity);
            return;
        }
        if (entity.getType() == TriggerMode.WECHAT) {
            applyWeChatStatus(vo, entity);
            return;
        }
        vo.setConnected(connectionRuntimeService.isConnected(entity.getId()));
    }

    private void applyWecomAiBotStatus(ConnectionVO vo, ConnectionEntity entity) {
        if (entity.getStatus() != TriggerStatus.ENABLED) {
            vo.setConnected(false);
            vo.setReason(WeComAiBotStatus.Reason.DISABLED.name());
            return;
        }
        WeComAiBotStatus status = connectionRuntimeService.wecomAiBotStatus(entity.getId());
        if (status == null) {
            status = WeComAiBotStatus.notStarted();
        }
        vo.setConnected(status.connected());
        vo.setReason(status.reason().name());
        vo.setDetail(status.detail());
    }

    private void applyWeChatStatus(ConnectionVO vo, ConnectionEntity entity) {
        if (entity.getStatus() != TriggerStatus.ENABLED) {
            vo.setConnected(false);
            vo.setReason(WeChatBotStatus.Reason.DISABLED.name());
            return;
        }
        WeChatBotStatus status = connectionRuntimeService.weChatBotStatus(entity.getId());
        if (status == null) {
            status = WeChatBotStatus.notStarted();
        }
        vo.setConnected(status.connected());
        vo.setReason(status.reason().name());
        vo.setDetail(status.detail());
    }
}
