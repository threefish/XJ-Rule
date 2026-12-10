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

package cn.xjbpm.rule.constant;

/**
 * 通用响应文本与校验提示。
 * <p>
 * 同一句文案会同时出现在注解（{@code message = ...}）与 service 手写校验中，
 * 必须同源，否则会出现“注解通过、service 拒绝”的不一致。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class Messages {

    /** 通用成功响应体 */
    public static final String OK = "ok";

    public static final String NOT_LOGGED_IN = "未获取到登录用户";

    public static final String UNKNOWN_ERROR = "未知错误";

    public static final String NAME_REQUIRED = "名称不能为空";

    public static final String NAME_TOO_LONG = "名称过长";

    private Messages() {
    }
}
