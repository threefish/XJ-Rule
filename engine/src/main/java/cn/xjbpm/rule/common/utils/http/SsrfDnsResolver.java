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

package cn.xjbpm.rule.common.utils.http;

import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 把出站校验放进 DNS 解析环节。
 * <p>
 * 校验与连接共用同一批地址，避免“校验时解析出公网地址、连接时重新解析到内网”的 DNS rebinding。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class SsrfDnsResolver implements DnsResolver {

    public static final SsrfDnsResolver INSTANCE = new SsrfDnsResolver();

    private SsrfDnsResolver() {
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        return SsrfValidator.resolveAndValidate(host);
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] addresses = resolve(host);
        return addresses[0].getCanonicalHostName();
    }
}
