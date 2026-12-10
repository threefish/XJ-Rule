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

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.properties.RuleServiceProperties;
import cn.xjbpm.rule.service.CaptchaService;
import cn.xjbpm.rule.service.ClientIpResolver;
import cn.xjbpm.rule.service.LoginAttemptService;
import cn.xjbpm.rule.service.RefreshTokenRegistry;
import cn.xjbpm.rule.service.SysUserService;
import cn.xjbpm.rule.utils.JwtUtil;
import cn.xjbpm.rule.vo.LoginVO;
import cn.xjbpm.rule.vo.common.ResultVO;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * @author 黄川 huchuc@vip.qq.com
 */
@RestController
@RequestMapping("/manage")
@RequiredArgsConstructor
@Slf4j
public class LoginManageApi {

    private final RuleServiceProperties ruleServiceProperties;
    private final SysUserService sysUserService;
    private final CaptchaService captchaService;
    private final LoginAttemptService loginAttemptService;
    private final RefreshTokenRegistry refreshTokenRegistry;
    private final ClientIpResolver clientIpResolver;

    @PostMapping("/login")
    public ResultVO<LoginVO.Response> login(@Validated @RequestBody LoginVO.Request request,
                                            HttpServletRequest httpRequest) {
        String ip = clientIpResolver.resolve(httpRequest);
        String username = request.getUsername();
        // IP 维度硬限流：撞库的主防线
        if (loginAttemptService.ipLocked(ip)) {
            return ResultVO.fail(429, "登录尝试次数过多，请稍后再试");
        }
        if (loginAttemptService.captchaRequired(ip, username)
                && !captchaService.verify(request.getCaptchaId(), request.getCaptchaCode(), ip)) {
            loginAttemptService.recordFailure(ip, username);
            return ResultVO.fail(400, "验证码错误或已过期");
        }
        // 账号维度只做节流，不做永久锁定：否则任何人失败几次就能把账号锁死
        sleep(loginAttemptService.accountDelayMillis(username));
        boolean accountAtLimit = loginAttemptService.accountAtLimit(username);
        try {
            SysUserService.UserWithRole user = sysUserService.authenticate(username, request.getPassword());
            loginAttemptService.reset(ip, username);
            return ResultVO.success(issueTokens(user));
        } catch (IllegalArgumentException e) {
            loginAttemptService.recordFailure(ip, username);
            if (accountAtLimit) {
                return ResultVO.fail(429, "登录尝试次数过多，请稍后再试");
            }
            return ResultVO.fail(401, e.getMessage());
        }
    }

    private void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PostMapping("/refresh")
    public ResultVO<LoginVO.Response> refresh(@Validated @RequestBody LoginVO.RefreshRequest request) {
        try {
            Claims claims = JwtUtil.parseToken(request.getRefreshToken(), ruleServiceProperties.getJwtSecret());
            Object username = claims.get(JwtUtil.CLAIM_USERNAME);
            if (!JwtUtil.isType(claims, JwtUtil.TOKEN_TYPE_REFRESH) || username == null) {
                return ResultVO.fail(401, "刷新令牌无效");
            }
            // 重新查库：停用、删除、改角色、改密在下一次刷新时立即生效
            SysUserService.UserWithRole user = sysUserService.findActive(username.toString());
            if (user == null) {
                return ResultVO.fail(401, "账号已失效，请重新登录");
            }
            if (JwtUtil.tokenVersion(claims) != tokenVersion(user)) {
                return ResultVO.fail(401, "登录状态已失效，请重新登录");
            }
            if (!refreshTokenRegistry.useOnce(claims.getId(),
                    claims.getExpiration() == null ? null : claims.getExpiration().toInstant())) {
                return ResultVO.fail(401, "刷新令牌已使用，请重新登录");
            }
            return ResultVO.success(issueTokens(user));
        } catch (ExpiredJwtException e) {
            return ResultVO.fail(401, "登录已过期，请重新登录");
        } catch (Exception e) {
            // 不打印令牌内容，只记录失败原因，避免刷新失败被静默吞掉
            log.warn("刷新令牌处理失败: {}", e.toString());
            return ResultVO.fail(401, "刷新令牌无效");
        }
    }

    private LoginVO.Response issueTokens(SysUserService.UserWithRole user) {
        long accessTtlMillis = ruleServiceProperties.getJwtAccessExpireMinutes() * 60_000L;
        long refreshTtlMillis = ruleServiceProperties.getJwtRefreshExpireMinutes() * 60_000L;
        String secret = ruleServiceProperties.getJwtSecret();
        String username = user.user().getUsername();
        String roleCode = user.roleCode();
        String roleName = user.role() == null ? null : user.role().getName();
        String displayName = user.user().getDisplayName() == null ? username : user.user().getDisplayName();
        long version = tokenVersion(user);
        return LoginVO.Response.builder()
                .username(username)
                .displayName(displayName)
                .roleCode(roleCode)
                .roleName(roleName)
                .token(JwtUtil.createAccessToken(username, secret, accessTtlMillis, version))
                .refreshToken(JwtUtil.createRefreshToken(username, secret, refreshTtlMillis, version))
                .expiresIn(accessTtlMillis / 1000)
                .refreshExpiresIn(refreshTtlMillis / 1000)
                .mustChangePassword(sysUserService.isPasswordChangeRequired(user.user()))
                .build();
    }

    private long tokenVersion(SysUserService.UserWithRole user) {
        return user.user().getTokenVersion() == null ? 0L : user.user().getTokenVersion();
    }

}
