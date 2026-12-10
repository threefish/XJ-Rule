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

package cn.xjbpm.rule.channel.wechat;

import lombok.Getter;

/**
 * iLink 接口失败。
 * <p>
 * 只保留可机读的结果码与上游文案，不携带请求头与令牌；-14 是登录态失效，
 * 与普通网络错误的重试策略不同。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Getter
public class WeChatApiException extends RuntimeException {

    /**
     * 上游 ret；网络/解析类失败为 null
     */
    private final Integer ret;

    /**
     * 上游 errcode
     */
    private final Integer errcode;

    /**
     * 上游 errmsg
     */
    private final String errmsg;

    public WeChatApiException(String message) {
        this(message, null, null, null);
    }

    public WeChatApiException(String message, Integer ret, Integer errcode, String errmsg) {
        super(message);
        this.ret = ret;
        this.errcode = errcode;
        this.errmsg = errmsg;
    }

    /**
     * 登录态失效：需要暂停并重新扫码，不应按普通失败快速重试
     */
    public boolean staleToken() {
        return (ret != null && ret == -14) || (errcode != null && errcode == -14);
    }
}