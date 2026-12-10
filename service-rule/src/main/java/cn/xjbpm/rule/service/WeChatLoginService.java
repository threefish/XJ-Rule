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

import cn.xjbpm.rule.channel.wechat.WeChatApiException;
import cn.xjbpm.rule.channel.wechat.WeChatILinkApi;
import cn.xjbpm.rule.common.utils.JsonUtils;
import cn.xjbpm.rule.engine.runtime.model.credentials.WeChatBotCredential;
import cn.xjbpm.rule.node.enums.TriggerStatus;
import cn.xjbpm.rule.properties.WeChatProperties;
import cn.xjbpm.rule.repository.ConnectionRepository;
import cn.xjbpm.rule.repository.CredentialsRepository;
import cn.xjbpm.rule.repository.entity.ConnectionEntity;
import cn.xjbpm.rule.repository.entity.CredentialsEntity;
import cn.xjbpm.rule.repository.enums.CredentialsType;
import cn.xjbpm.rule.vo.CredentialsVO;
import cn.xjbpm.rule.vo.WeChatLoginVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 个人微信扫码登录。
 * <p>
 * 扫码会话只存在内存：qrcode 与 bot_token 都是一次性凭据，落库只会留下失效地址。
 * 确认成功后只把加密凭据写库，前端拿到的是 credentialId，而不是任何令牌。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WeChatLoginService {

    private static final String DEFAULT_CREDENTIAL_NAME_PREFIX = "微信机器人-";
    private static final DateTimeFormatter NAME_SUFFIX = DateTimeFormatter.ofPattern("MMdd-HHmmss");
    private static final Pattern VERIFY_CODE = Pattern.compile("^\\d{4,8}$");

    private final WeChatProperties properties;
    private final WeChatILinkApi iLinkApi;
    private final CredentialsRepository credentialsRepository;
    private final CredentialsService credentialsService;
    private final ConnectionRepository connectionRepository;
    private final ConnectionRuntimeService connectionRuntimeService;

    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();

    public WeChatLoginVO.Session start(Long connectionId) {
        cleanupExpired();
        ConnectionEntity connection = connectionId == null ? null
                : connectionRepository.findById(connectionId).orElse(null);
        List<String> localTokens = localTokens(connection);
        String baseUrl;
        WeChatILinkApi.QrCode qrCode;
        try {
            baseUrl = iLinkApi.normalizeBaseUrl(null);
            qrCode = iLinkApi.fetchQrCode(baseUrl, localTokens);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("获取微信二维码被中断，请重试");
        } catch (IOException | WeChatApiException e) {
            log.warn("获取微信二维码失败: {}", e.getMessage());
            throw new IllegalStateException("获取微信二维码失败，请稍后重试");
        }
        SessionState session = new SessionState(
                UUID.randomUUID().toString(),
                connectionId,
                connection == null ? null : connection.getCredentialId(),
                baseUrl,
                List.copyOf(localTokens),
                qrCode.qrcode(),
                qrCode.qrContent(),
                LocalDateTime.now().plusMinutes(Math.max(1, properties.getLoginSessionTtlMinutes())));
        sessions.put(session.loginId, session);
        log.info("微信扫码会话已创建: connectionId={}", connectionId);
        return snapshot(session);
    }

    public WeChatLoginVO.Session status(String loginId, String verifyCode) {
        cleanupExpired();
        SessionState session = sessions.get(loginId);
        if (session == null) {
            throw new IllegalArgumentException("扫码会话已失效，请重新获取二维码");
        }
        if (verifyCode != null && !verifyCode.isBlank()) {
            if (!VERIFY_CODE.matcher(verifyCode).matches()) {
                throw new IllegalArgumentException("验证码为 4-8 位数字");
            }
            session.pendingVerifyCode = verifyCode;
        }
        if (terminal(session.status) || !session.polling.compareAndSet(false, true)) {
            return snapshot(session);
        }
        try {
            WeChatILinkApi.QrStatus status = iLinkApi.pollQrStatus(
                    session.baseUrl, session.qrcode, session.pendingVerifyCode);
            handle(session, status, verifyCode != null && !verifyCode.isBlank());
        } catch (RuntimeException e) {
            log.warn("微信扫码状态处理失败: loginId={}, error={}", loginId, e.getMessage());
            session.message = "扫码状态查询失败，请稍后重试";
        } finally {
            session.polling.set(false);
        }
        return snapshot(session);
    }

    public void cancel(String loginId) {
        if (loginId == null) {
            return;
        }
        sessions.remove(loginId);
    }

    private void handle(SessionState session, WeChatILinkApi.QrStatus status, boolean verifyCodeSubmitted) {
        String upstream = status.status();
        if (upstream == null) {
            session.status = WeChatLoginVO.Status.WAITING;
            return;
        }
        switch (upstream) {
            case "scaned" -> {
                session.status = WeChatLoginVO.Status.SCANNED;
                session.message = null;
            }
            case "need_verifycode", "confirmed_but_need_verifycode" -> {
                session.status = WeChatLoginVO.Status.NEED_VERIFY_CODE;
                session.message = verifyCodeSubmitted ? "验证码不正确，请重新输入" : "请输入手机微信上显示的验证码";
                // 被拒绝的验证码不能留在会话里反复重试，否则会把「输错一次」放大成「错误次数过多」
                session.pendingVerifyCode = null;
                return;
            }
            case "verify_code_blocked" -> {
                session.status = WeChatLoginVO.Status.VERIFY_CODE_BLOCKED;
                session.message = "验证码错误次数过多，请重新扫码";
                session.qrContent = null;
                session.pendingVerifyCode = null;
                return;
            }
            case "expired" -> {
                refreshQrCode(session);
                return;
            }
            case "scaned_but_redirect" -> handleRedirect(session, status.redirectHost());
            case "confirmed" -> {
                handleConfirmed(session, status);
                return;
            }
            case "binded_redirect" -> handleAlreadyBound(session);
            case "wait" -> {
                session.status = WeChatLoginVO.Status.WAITING;
                session.message = null;
            }
            default -> {
                session.status = WeChatLoginVO.Status.WAITING;
                session.message = "未知扫码状态: " + upstream;
            }
        }
        session.pendingVerifyCode = null;
    }

    private void handleRedirect(SessionState session, String redirectHost) {
        session.status = WeChatLoginVO.Status.SCANNED;
        session.message = null;
        if (redirectHost == null || redirectHost.isBlank()) {
            return;
        }
        String candidate = redirectHost.contains("://") ? redirectHost : "https://" + redirectHost;
        try {
            session.baseUrl = iLinkApi.normalizeBaseUrl(candidate);
            log.info("微信扫码登录切换到重定向节点: loginId={}", session.loginId);
        } catch (RuntimeException e) {
            session.message = "登录节点切换未通过出站校验，请检查白名单配置";
            log.warn("微信扫码重定向节点被拒绝: loginId={}, error={}", session.loginId, e.getMessage());
        }
    }

    private void handleConfirmed(SessionState session, WeChatILinkApi.QrStatus status) {
        String botToken = status.botToken();
        String botId = status.ilinkBotId();
        if (botToken == null || botToken.isBlank() || botId == null || botId.isBlank()) {
            session.status = WeChatLoginVO.Status.EXPIRED;
            session.qrContent = null;
            session.message = "扫码确认缺少机器人凭据，请重新扫码";
            return;
        }
        String baseUrl;
        try {
            baseUrl = iLinkApi.normalizeBaseUrl(status.baseUrl());
        } catch (RuntimeException e) {
            session.status = WeChatLoginVO.Status.EXPIRED;
            session.qrContent = null;
            session.message = "扫码返回的接入地址未通过出站校验，请检查白名单配置";
            log.warn("微信扫码返回的 baseurl 被拒绝: loginId={}, error={}", session.loginId, e.getMessage());
            return;
        }
        WeChatBotCredential credential = new WeChatBotCredential();
        credential.setBotToken(botToken);
        credential.setIlinkBotId(botId);
        credential.setIlinkUserId(status.ilinkUserId());
        credential.setBaseUrl(baseUrl);

        CredentialsEntity existing = findByBotId(botId);
        String name = existing != null ? existing.getName()
                : DEFAULT_CREDENTIAL_NAME_PREFIX + LocalDateTime.now().format(NAME_SUFFIX);
        Long credentialId = saveCredential(existing == null ? null : existing.getId(), name, credential);

        session.credentialId = credentialId;
        session.credentialName = name;
        session.status = WeChatLoginVO.Status.CONFIRMED;
        session.qrContent = null;
        session.message = null;
        session.pendingVerifyCode = null;
        log.info("微信扫码绑定成功: connectionId={}, credentialId={}", session.connectionId, credentialId);
        restartConnection(session.connectionId);
    }

    private void handleAlreadyBound(SessionState session) {
        session.status = WeChatLoginVO.Status.ALREADY_BOUND;
        session.qrContent = null;
        session.pendingVerifyCode = null;
        if (session.initialCredentialId != null) {
            session.credentialId = session.initialCredentialId;
            session.credentialName = credentialName(session.initialCredentialId);
            session.message = "该微信号已绑定当前连接，无需重复扫码";
        } else {
            session.message = "该微信号已绑定其他实例，无法在此接入";
        }
    }

    private void refreshQrCode(SessionState session) {
        if (session.refreshCount >= Math.max(0, properties.getMaxQrRefreshCount())) {
            session.status = WeChatLoginVO.Status.EXPIRED;
            session.qrContent = null;
            session.message = "二维码已过期，请重新扫码";
            return;
        }
        try {
            WeChatILinkApi.QrCode qrCode = iLinkApi.fetchQrCode(session.baseUrl, session.localTokens);
            session.qrcode = qrCode.qrcode();
            session.qrContent = qrCode.qrContent();
            session.refreshCount++;
            session.status = WeChatLoginVO.Status.WAITING;
            session.message = "二维码已刷新，请重新扫码";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | WeChatApiException e) {
            session.message = "二维码刷新失败，请稍后重试";
            log.warn("刷新微信二维码失败: loginId={}, error={}", session.loginId, e.getMessage());
        }
    }

    private List<String> localTokens(ConnectionEntity connection) {
        if (connection == null || connection.getCredentialId() == null) {
            return List.of();
        }
        CredentialsEntity entity = credentialsRepository.findById(connection.getCredentialId()).orElse(null);
        if (entity == null || entity.getType() != CredentialsType.wechat_bot) {
            return List.of();
        }
        WeChatBotCredential credential = JsonUtils.json2Obj(entity.getAuthData(), WeChatBotCredential.class);
        if (credential == null || credential.getBotToken() == null || credential.getBotToken().isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>(1);
        tokens.add(credential.getBotToken());
        return tokens;
    }

    private CredentialsEntity findByBotId(String botId) {
        for (CredentialsEntity entity : credentialsRepository.findByType(CredentialsType.wechat_bot)) {
            WeChatBotCredential credential = JsonUtils.json2Obj(entity.getAuthData(), WeChatBotCredential.class);
            if (credential != null && botId.equals(credential.getIlinkBotId())) {
                return entity;
            }
        }
        return null;
    }

    private String credentialName(Long credentialId) {
        return credentialsRepository.findById(credentialId)
                .map(CredentialsEntity::getName)
                .orElse(null);
    }

    private Long saveCredential(Long id, String name, WeChatBotCredential credential) {
        CredentialsVO.Save save = new CredentialsVO.Save();
        save.setId(id);
        save.setType(CredentialsType.wechat_bot);
        save.setName(name);
        save.setAuthData(JsonUtils.obj2Json(credential));
        return credentialsService.save(save);
    }

    private void restartConnection(Long connectionId) {
        if (connectionId == null) {
            return;
        }
        ConnectionEntity connection = connectionRepository.findById(connectionId).orElse(null);
        if (connection == null || connection.getStatus() != TriggerStatus.ENABLED) {
            return;
        }
        try {
            connectionRuntimeService.restart(connectionId);
        } catch (RuntimeException e) {
            log.warn("微信重新绑定后重启连接失败，请手动禁用再启用: connectionId={}, error={}",
                    connectionId, e.getMessage());
        }
    }

    private WeChatLoginVO.Session snapshot(SessionState session) {
        WeChatLoginVO.Session response = new WeChatLoginVO.Session();
        response.setLoginId(session.loginId);
        response.setStatus(session.status);
        response.setQrContent(session.qrContent);
        response.setExpiresAt(session.expiresAt);
        response.setRefreshRemaining(Math.max(0, properties.getMaxQrRefreshCount() - session.refreshCount));
        response.setMessage(session.message);
        response.setCredentialId(session.credentialId);
        response.setCredentialName(session.credentialName);
        return response;
    }

    private boolean terminal(WeChatLoginVO.Status status) {
        return status == WeChatLoginVO.Status.CONFIRMED
                || status == WeChatLoginVO.Status.EXPIRED
                || status == WeChatLoginVO.Status.VERIFY_CODE_BLOCKED
                || status == WeChatLoginVO.Status.ALREADY_BOUND;
    }

    private void cleanupExpired() {
        LocalDateTime now = LocalDateTime.now();
        sessions.entrySet().removeIf(entry -> now.isAfter(entry.getValue().expiresAt));
    }

    private static final class SessionState {

        private final String loginId;
        private final Long connectionId;
        private final Long initialCredentialId;
        private final List<String> localTokens;
        private final LocalDateTime expiresAt;
        private final AtomicBoolean polling = new AtomicBoolean(false);
        private volatile String baseUrl;
        private volatile String qrcode;
        private volatile String qrContent;
        private volatile int refreshCount;
        private volatile WeChatLoginVO.Status status = WeChatLoginVO.Status.WAITING;
        private volatile String message;
        private volatile Long credentialId;
        private volatile String credentialName;
        private volatile String pendingVerifyCode;

        private SessionState(String loginId, Long connectionId, Long initialCredentialId, String baseUrl,
                             List<String> localTokens, String qrcode, String qrContent, LocalDateTime expiresAt) {
            this.loginId = loginId;
            this.connectionId = connectionId;
            this.initialCredentialId = initialCredentialId;
            this.baseUrl = baseUrl;
            this.localTokens = localTokens;
            this.qrcode = qrcode;
            this.qrContent = qrContent;
            this.expiresAt = expiresAt;
        }
    }
}