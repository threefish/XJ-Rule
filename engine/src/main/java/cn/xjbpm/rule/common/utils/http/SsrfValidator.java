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

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SSRF 防护工具。
 * <p>
 * 默认拒绝回环、私网、链路本地、运营商级 NAT、组播、保留地址与常见云元数据主机名，
 * 并支持可选的域名白名单。{@code allowPrivateNetworks} 仅用于明确的自建服务场景，
 * 由 {@code rule.egress} 配置统一设置。
 */
public final class SsrfValidator {

    private static final Set<String> BLOCKED_HOSTS = Set.of(
            "metadata.google.internal",
            "metadata.goog",
            "instance-data",
            "instance-data.ec2.internal",
            "metadata.azure.com",
            "kubernetes.default",
            "kubernetes.default.svc"
    );

    private static volatile boolean allowPrivateNetworks = false;
    private static volatile List<String> allowedHosts = List.of();

    private SsrfValidator() {
    }

    public static void configure(boolean allowPrivate, List<String> allowed) {
        allowPrivateNetworks = allowPrivate;
        allowedHosts = normalizeAllowedHosts(allowed);
    }

    /**
     * 校验 URL 是否安全（默认策略）
     *
     * @throws SecurityException 如果 URL 指向内网或未授权的地址
     */
    public static void validate(String url) {
        validate(url, allowPrivateNetworks, allowedHosts);
    }

    public static void validate(String url, boolean allowPrivate, List<String> allowed) {
        if (url == null || url.isBlank()) {
            throw new SecurityException("URL 不能为空");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (Exception e) {
            throw new SecurityException("URL 格式非法");
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new SecurityException("地址必须以 http:// 或 https:// 开头");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SecurityException("URL 缺少主机名");
        }
        validateHost(host, allowPrivate, allowed);
    }

    /**
     * 校验主机（用于 ssh 远端等非 http 场景）
     */
    public static void validateHost(String host) {
        validateHost(host, allowPrivateNetworks, allowedHosts);
    }

    public static void validateHost(String host, boolean allowPrivate, List<String> allowed) {
        try {
            resolveAndValidate(host, allowPrivate, allowed);
        } catch (UnknownHostException e) {
            throw new SecurityException("无法解析主机名: " + normalizeHost(host));
        }
    }

    /**
     * 解析主机并完成全部校验，返回本次校验过的地址。
     * <p>
     * 供 HttpClient 的 {@code DnsResolver} 使用：校验用的地址与建立连接用的地址是同一批，
     * 消除“校验时解析一次、连接时再解析一次”的 DNS rebinding 窗口。
     *
     * @throws SecurityException    主机被白名单或内网规则拒绝
     * @throws UnknownHostException 无法解析，由调用方按连接错误处理
     */
    public static InetAddress[] resolveAndValidate(String host) throws UnknownHostException {
        return resolveAndValidate(host, allowPrivateNetworks, allowedHosts);
    }

    public static InetAddress[] resolveAndValidate(String host, boolean allowPrivate, List<String> allowed)
            throws UnknownHostException {
        String normalized = normalizeHost(host);
        if (normalized.isEmpty()) {
            throw new SecurityException("主机名不能为空");
        }
        List<String> allowlist = normalizeAllowedHosts(allowed);
        if (!allowlist.isEmpty() && allowlist.stream().noneMatch(entry -> hostMatches(normalized, entry))) {
            throw new SecurityException("目标主机不在出站白名单内: " + normalized);
        }
        if (!allowPrivate && isBlockedHostName(normalized)) {
            throw new SecurityException("禁止访问云元数据或内部主机名: " + normalized);
        }
        InetAddress[] addresses = InetAddress.getAllByName(normalized);
        if (!allowPrivate) {
            for (InetAddress address : addresses) {
                if (isInternalIp(address)) {
                    throw new SecurityException("禁止访问内网地址: " + normalized);
                }
            }
        }
        return addresses;
    }

    /**
     * 校验 Git 等远端地址：支持 http/https、ssh:// 与 git@host:path
     */
    public static void validateRemote(String remoteUrl) {
        if (remoteUrl == null || remoteUrl.isBlank()) {
            throw new SecurityException("远端地址不能为空");
        }
        String url = remoteUrl.trim();
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            validate(url);
            return;
        }
        if (lower.startsWith("ssh://")) {
            String host;
            try {
                host = URI.create(url).getHost();
            } catch (Exception e) {
                throw new SecurityException("远端地址格式非法");
            }
            validateHost(host);
            return;
        }
        int at = url.indexOf('@');
        int colon = url.indexOf(':', at + 1);
        if (at > 0 && colon > at + 1) {
            validateHost(url.substring(at + 1, colon));
            return;
        }
        throw new SecurityException("仅允许 http/https/ssh 远端地址");
    }

    private static String normalizeHost(String host) {
        String value = host == null ? "" : host.trim();
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        while (value.endsWith(".")) {
            value = value.substring(0, value.length() - 1);
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static List<String> normalizeAllowedHosts(List<String> allowed) {
        if (allowed == null || allowed.isEmpty()) {
            return List.of();
        }
        return allowed.stream()
                .filter(entry -> entry != null && !entry.isBlank())
                .map(entry -> entry.trim().toLowerCase(Locale.ROOT))
                .map(entry -> entry.startsWith(".") ? entry.substring(1) : entry)
                .filter(entry -> !entry.isEmpty())
                .distinct()
                .toList();
    }

    private static boolean hostMatches(String host, String allowedEntry) {
        return host.equals(allowedEntry) || host.endsWith("." + allowedEntry);
    }

    private static boolean isBlockedHostName(String host) {
        return BLOCKED_HOSTS.contains(host) || host.endsWith(".internal") || host.endsWith(".local");
    }

    private static boolean isInternalIp(InetAddress addr) {
        byte[] bytes = addr.getAddress();
        if (bytes.length == 16) {
            if (isIpv4Mapped(bytes)) {
                return isInternalIpv4(bytes, 12);
            }
            // :: 与 ::1
            boolean allZero = true;
            for (int i = 0; i < 15; i++) {
                if (bytes[i] != 0) {
                    allZero = false;
                    break;
                }
            }
            if (allZero && (bytes[15] == 0 || bytes[15] == 1)) {
                return true;
            }
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            // fc00::/7 唯一本地地址
            if ((first & 0xfe) == 0xfc) {
                return true;
            }
            // fe80::/10 链路本地
            if (first == 0xfe && (second & 0xc0) == 0x80) {
                return true;
            }
            return addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()
                    || addr.isAnyLocalAddress() || addr.isMulticastAddress();
        }
        return isInternalIpv4(bytes, 0);
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xff) == 0xff && (bytes[11] & 0xff) == 0xff;
    }

    private static boolean isInternalIpv4(byte[] bytes, int offset) {
        int a = bytes[offset] & 0xff;
        int b = bytes[offset + 1] & 0xff;
        int c = bytes[offset + 2] & 0xff;
        // 0.0.0.0/8、10/8、127/8
        if (a == 0 || a == 10 || a == 127) {
            return true;
        }
        // 100.64/10 运营商级 NAT（含 100.100.100.200 元数据地址）
        if (a == 100 && b >= 64 && b <= 127) {
            return true;
        }
        // 169.254/16 链路本地（含 AWS/GCP/Azure 元数据）
        if (a == 169 && b == 254) {
            return true;
        }
        // 172.16/12
        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }
        // 192.168/16
        if (a == 192 && b == 168) {
            return true;
        }
        // 192.0.0/24 IETF 协议分配
        if (a == 192 && b == 0 && c == 0) {
            return true;
        }
        // 198.18/15 基准测试
        if (a == 198 && (b == 18 || b == 19)) {
            return true;
        }
        // 224/4 组播与 240/4 保留
        return a >= 224;
    }
}
