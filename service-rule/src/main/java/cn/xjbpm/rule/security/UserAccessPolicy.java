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

package cn.xjbpm.rule.security;

import cn.xjbpm.rule.service.UserContext;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;

import java.util.List;

/**
 * 普通用户的接口白名单兜底。
 * <p>
 * 接口授权以控制器上的 {@link RequireRole} 声明为准；这里只保留登录态自身必需的路径，
 * 用于注解缺失时的兜底放行。未标注且不在白名单内的 /manage/** 请求一律拒绝。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
public class UserAccessPolicy {

    /**
     * 兜底路径：个人资料与登出
     */
    private static final List<String> USER_ALLOWED_PATTERNS = List.of(
            "/manage/me",
            "/manage/me/password",
            "/manage/me/profile",
            "/manage/logout"
    );

    private final AntPathMatcher matcher = new AntPathMatcher();

    public boolean canAccess(UserContext.CurrentUser user, String path) {
        if (user == null || path == null) {
            return false;
        }
        if (user.admin()) {
            return true;
        }
        return USER_ALLOWED_PATTERNS.stream().anyMatch(pattern -> matcher.match(pattern, path));
    }

    public List<String> allowedPatterns() {
        return USER_ALLOWED_PATTERNS;
    }
}
