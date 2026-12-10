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

import cn.xjbpm.rule.constant.Messages;
import cn.xjbpm.rule.repository.entity.SysRoleEntity;

import java.util.function.Supplier;

/**
 * 当前用户上下文（基于 ThreadLocal）
 * <p>
 * HTTP 请求由 AuthInterceptor 设置，SSE / 自动化 / 后台任务必须显式捕获并传递，
 * 并在 finally 中 clear()。它只回答“谁”，不负责“哪个会话”（见 SessionContext）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class UserContext {

    public record CurrentUser(String username, String roleCode, boolean admin) {
    }

    private static final ThreadLocal<CurrentUser> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    public static void setCurrent(CurrentUser user) {
        if (user == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(user);
        }
    }

    public static CurrentUser current() {
        return CURRENT.get();
    }

    /**
     * 兼容旧调用：只设置用户名，按普通用户处理
     */
    public static void setUsername(String username) {
        CURRENT.set(new CurrentUser(username, SysRoleEntity.CODE_USER, false));
    }

    public static String getUsername() {
        CurrentUser user = CURRENT.get();
        return user == null ? null : user.username();
    }

    /**
     * 当前用户名；无上下文或为空时抛 IllegalStateException
     */
    public static String requireUsername() {
        return requireUsername(() -> new IllegalStateException(Messages.NOT_LOGGED_IN));
    }

    /**
     * 当前用户名；缺省时由调用方决定抛哪种异常（各层异常类型不同，不能统一替换）
     */
    public static String requireUsername(Supplier<RuntimeException> onMissing) {
        String username = getUsername();
        if (username == null || username.isBlank()) {
            throw onMissing.get();
        }
        return username;
    }

    public static boolean isAdmin() {
        CurrentUser user = CURRENT.get();
        return user != null && user.admin();
    }

    /**
     * 当前用户名；无上下文时回退 system（仅后台任务使用）
     */
    public static String stamp() {
        String username = getUsername();
        return (username == null || username.isBlank()) ? "system" : username;
    }

    /**
     * 是否可访问指定归属的数据：管理员放行，普通用户必须 owner 匹配
     */
    public static boolean canAccessOwner(String ownerId) {
        CurrentUser user = CURRENT.get();
        if (user == null) {
            return false;
        }
        if (user.admin()) {
            return true;
        }
        return user.username() != null && user.username().equals(ownerId);
    }

    public static void clear() {
        CURRENT.remove();
    }
}
