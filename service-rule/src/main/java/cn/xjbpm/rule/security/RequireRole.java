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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 接口访问角色声明。
 * <p>
 * 管理端接口必须显式标注：{@link Role#ANY} 表示任意已登录用户可访问，
 * {@link Role#ADMIN} 表示仅管理员。方法级声明优先于类级声明。
 * 未标注且不在白名单内的 /manage/** 请求一律 403，避免新增接口默认放行。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequireRole {

    Role value();

    enum Role {
        ADMIN,
        ANY
    }
}
