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

package cn.xjbpm.rule.repository.entity;

import cn.xjbpm.rule.constant.TimeFormats;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 站点实体（静态网页托管）
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Entity
@Table(name = "rule_flow_site", indexes = {
        @Index(name = "idx_site_owner", columnList = "owner_id")
})
@Data
@NoArgsConstructor
@EntityListeners(AuditingEntityListener.class)
public class SiteEntity {

    public static final String ACCESS_MODE_PUBLIC = "PUBLIC";
    public static final String ACCESS_MODE_CODE = "ACCESS_CODE";

    public static final String SOURCE_AI = "AI";
    public static final String SOURCE_MANUAL = "MANUAL";

    /** 入口页固定：不作为管理项暴露，AI 工具也不接受传入，站点要有多页就自己从 index.html 里链接 */
    public static final String ENTRY_PAGE = "index.html";

    /** 隔离策略：跟随全局配置 */
    public static final String SANDBOX_INHERIT = "INHERIT";
    /** 隔离策略：强制开启 CSP sandbox */
    public static final String SANDBOX_ON = "ON";
    /** 隔离策略：强制关闭 CSP sandbox */
    public static final String SANDBOX_OFF = "OFF";

    /** 去歧义 Base32 字符集；26 位约 130 bit 熵，在线枚举不可行 */
    private static final String ACCESS_CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int ACCESS_CODE_LENGTH = 26;
    /** 哈希域前缀：避免同一库里的其他 SHA-256 摘要被拿来交叉比对 */
    private static final String ACCESS_CODE_HASH_PREFIX = "xj-rule:site-access-code:";
    private static final SecureRandom RANDOM = new SecureRandom();

    public static String generateAccessCode() {
        StringBuilder sb = new StringBuilder(ACCESS_CODE_LENGTH);
        for (int i = 0; i < ACCESS_CODE_LENGTH; i++) {
            sb.append(ACCESS_CODE_CHARS.charAt(RANDOM.nextInt(ACCESS_CODE_CHARS.length())));
        }
        return sb.toString();
    }

    /**
     * 门禁统一按忽略大小写与首尾空白比较，存库与校验都必须先归一化
     */
    public static String normalizeAccessCode(String code) {
        return code == null ? null : code.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 访问码 SHA-256（小写 hex）。码本身有 130 bit 熵，不需要加盐；
     * 门禁只比较该值，库泄露也拿不到可直接使用的访问码。
     */
    public static String hashAccessCode(String code) {
        String normalized = normalizeAccessCode(code);
        if (normalized == null || normalized.isEmpty()) {
            return null;
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((ACCESS_CODE_HASH_PREFIX + normalized).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    /**
     * 站点标识，同时作为 {sitePath}/{siteKey} 目录名与 URL 片段
     */
    @Column(name = "site_key", nullable = false, unique = true, length = 64)
    private String siteKey;

    @Column(name = "name", nullable = false, length = 128)
    private String name;

    @Column(name = "description", length = 512)
    private String description;

    /**
     * 入口文件，访问 /s/{siteKey} 时跳转到该文件；固定 {@link #ENTRY_PAGE}
     */
    @Column(name = "entry_page", nullable = false, length = 128)
    private String entryPage = ENTRY_PAGE;

    /**
     * PUBLIC / ACCESS_CODE
     */
    @Column(name = "access_mode", nullable = false, length = 16)
    private String accessMode = ACCESS_MODE_PUBLIC;

    /**
     * 访问码密文（rule.encryption 开启时由 CryptoService 加密），仅 ACCESS_CODE 模式有值。
     * 门禁校验不读该字段；展示时解密，历史明文由 CryptoService 原样返回
     */
    @Column(name = "access_code", unique = true, length = 512)
    private String accessCode;

    /**
     * 访问码 SHA-256，门禁只与该值做常量时间比较
     */
    @Column(name = "access_code_hash", unique = true, length = 64)
    private String accessCodeHash;

    /**
     * 访问码版本：重置访问码或重新开启访问码模式时递增，使已签发的门禁 Cookie 全部失效
     */
    @Column(name = "access_code_version", nullable = false)
    private Integer accessCodeVersion = 0;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled = true;

    /**
     * CSP sandbox 站点级覆盖：null 表示跟随全局配置 {@code rule.site.sandbox}，
     * true 强制隔离，false 放开隔离（站点需要 localStorage 时由管理员显式关闭）
     */
    @Column(name = "sandbox_enabled")
    private Boolean sandboxEnabled;

    /**
     * AI / MANUAL
     */
    @Column(name = "source", nullable = false, length = 16)
    private String source = SOURCE_MANUAL;

    /**
     * 创建该站点的对话会话，便于回溯
     */
    @Column(name = "create_session_id", length = 64)
    private String createSessionId;

    /**
     * 文件数量（磁盘扫描得出，仅用于列表展示）
     */
    @Column(name = "file_count", nullable = false)
    private Integer fileCount = 0;

    /**
     * 文件总字节数
     */
    @Column(name = "total_size", nullable = false)
    private Long totalSize = 0L;

    @Column(name = "last_write_time")
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime lastWriteTime;

    /**
     * 归属用户（创建者），管理页按该字段筛选，对话工具只能操作当前用户名下的站点
     */
    @Column(name = "owner_id", nullable = false, length = 64)
    private String ownerId;

    @Column(name = "create_time", nullable = false, updatable = false)
    @CreatedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime createTime;

    @Column(name = "update_time", nullable = false)
    @LastModifiedDate
    @JsonFormat(pattern = TimeFormats.DATE_TIME_PATTERN, timezone = TimeFormats.ZONE_GMT8)
    private LocalDateTime updateTime;
}
