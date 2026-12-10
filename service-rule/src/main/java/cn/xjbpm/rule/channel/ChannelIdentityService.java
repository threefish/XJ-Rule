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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.properties.ChannelProperties;
import cn.xjbpm.rule.repository.ChannelIdentityRepository;
import cn.xjbpm.rule.repository.ChannelPairingRepository;
import cn.xjbpm.rule.repository.entity.ChannelIdentityEntity;
import cn.xjbpm.rule.repository.entity.ChannelPairingEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 通道身份：微信发送者 ↔ 平台账号。
 * <p>
 * 严格绑定策略——未绑定的发送者只拿到配对码，不开对话轮次。原因是全链路按 owner_id 隔离数据，
 * 让陌生发送者借用别人的会话记忆与文件，等于把一个人的数据暴露给另一个人。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ChannelIdentityService {

    /**
     * 去掉容易看错的字符（0/O、1/I/L）
     */
    private static final char[] CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ".toCharArray();
    private static final int CODE_LENGTH = 8;

    private final ChannelIdentityRepository identityRepository;
    private final ChannelPairingRepository pairingRepository;
    private final ChannelProperties channelProperties;

    private final SecureRandom random = new SecureRandom();

    /**
     * 解析发送者对应的平台账号。
     *
     * @return 未绑定时返回 empty
     */
    public Optional<ChannelIdentityEntity> resolve(Long connectionId, String channelUserId) {
        if (connectionId == null || channelUserId == null || channelUserId.isBlank()) {
            return Optional.empty();
        }
        return identityRepository.findByConnectionIdAndChannelUserId(connectionId, channelUserId);
    }

    /**
     * 取（或新建）该发送者的配对码。同一发送者在有效期内复用同一个码，避免刷屏后拿到一串码。
     */
    @Transactional(rollbackFor = Exception.class)
    public String issuePairingCode(Long connectionId, String channelType, String channelUserId, String displayName) {
        LocalDateTime now = LocalDateTime.now();
        Optional<ChannelPairingEntity> existing = pairingRepository
                .findFirstByConnectionIdAndChannelUserIdAndStatusAndExpireTimeAfterOrderByIdDesc(
                        connectionId, channelUserId, ChannelPairingEntity.STATUS_PENDING, now);
        if (existing.isPresent()) {
            return existing.get().getCode();
        }
        ChannelPairingEntity pairing = new ChannelPairingEntity();
        pairing.setCode(newCode());
        pairing.setConnectionId(connectionId);
        pairing.setChannelType(channelType);
        pairing.setChannelUserId(channelUserId);
        pairing.setDisplayName(displayName);
        pairing.setStatus(ChannelPairingEntity.STATUS_PENDING);
        pairing.setExpireTime(now.plusHours(Math.max(1, channelProperties.getPairingTtlHours())));
        pairingRepository.save(pairing);
        log.info("生成通道配对码: connectionId={}, channelType={}, channelUserId={}, code={}",
                connectionId, channelType, channelUserId, pairing.getCode());
        return pairing.getCode();
    }

    /**
     * 用户在 Web 端输入配对码完成绑定。重复绑定按最新一次覆盖（换账号或重新扫码都走这里）。
     *
     * @return 绑定成功的身份记录
     * @throws IllegalArgumentException 配对码无效或已过期
     */
    @Transactional(rollbackFor = Exception.class)
    public ChannelIdentityEntity bind(String ownerId, String code) {
        ChannelPairingEntity pairing = pairingRepository
                .findFirstByCodeAndStatusAndExpireTimeAfter(trim(code), ChannelPairingEntity.STATUS_PENDING, LocalDateTime.now())
                .orElseThrow(() -> new IllegalArgumentException("配对码无效或已过期，请在微信里重新获取"));
        ChannelIdentityEntity identity = identityRepository
                .findByConnectionIdAndChannelUserId(pairing.getConnectionId(), pairing.getChannelUserId())
                .orElseGet(ChannelIdentityEntity::new);
        identity.setConnectionId(pairing.getConnectionId());
        identity.setChannelType(pairing.getChannelType());
        identity.setChannelUserId(pairing.getChannelUserId());
        identity.setOwnerId(ownerId);
        identity.setDisplayName(pairing.getDisplayName());
        identityRepository.save(identity);

        pairing.setStatus(ChannelPairingEntity.STATUS_BOUND);
        pairing.setBindTime(LocalDateTime.now());
        pairingRepository.save(pairing);
        log.info("通道身份绑定完成: connectionId={}, channelUserId={}, ownerId={}, code={}",
                pairing.getConnectionId(), pairing.getChannelUserId(), ownerId, pairing.getCode());
        return identity;
    }

    /**
     * 当前账号在本平台的所有通道绑定，供个人中心展示与解绑。
     */
    public List<ChannelIdentityEntity> listByOwner(String ownerId) {
        return identityRepository.findAllByOwnerId(ownerId);
    }

    /**
     * 解绑：解掉之后该微信用户重新变成「未绑定」，下一次发消息只会拿到新的配对码。
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean unbind(String ownerId, Long identityId) {
        ChannelIdentityEntity identity = identityRepository.findById(identityId).orElse(null);
        if (identity == null || !identity.getOwnerId().equals(ownerId)) {
            return false;
        }
        identityRepository.delete(identity);
        log.info("通道身份解绑: identityId={}, connectionId={}, channelUserId={}, ownerId={}",
                identityId, identity.getConnectionId(), identity.getChannelUserId(), ownerId);
        return true;
    }

    /**
     * 过期配对码置为 EXPIRED，由通道清理任务调用
     */
    @Transactional(rollbackFor = Exception.class)
    public int expireStalePairings() {
        List<ChannelPairingEntity> stale = pairingRepository
                .findAllByStatusAndExpireTimeBefore(ChannelPairingEntity.STATUS_PENDING, LocalDateTime.now());
        stale.forEach(pairing -> pairing.setStatus(ChannelPairingEntity.STATUS_EXPIRED));
        if (!stale.isEmpty()) {
            pairingRepository.saveAll(stale);
        }
        return stale.size();
    }

    private String newCode() {
        for (int attempt = 0; attempt < 5; attempt++) {
            StringBuilder builder = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) {
                builder.append(CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)]);
            }
            String code = builder.toString();
            if (!pairingRepository.existsByCode(code)) {
                return code;
            }
        }
        throw new IllegalStateException("配对码生成失败，请重试");
    }

    private String trim(String code) {
        return code == null ? "" : code.trim().toUpperCase();
    }
}
