/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.properties;

import cn.xjbpm.rule.constant.FileTypes;
import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * 站点（静态网页托管）配置属性
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
@Slf4j
@Component
@ConfigurationProperties(prefix = "rule.site")
public class SiteProperties {

    /**
     * 站点根目录，每个站点一个子目录：{path}/{siteKey}/
     */
    private String path = System.getProperty("user.home") + File.separator + "xj-rule" + File.separator + "sites";

    /**
     * 单文件大小上限（KB）
     */
    private int maxFileSizeKb = 512;

    /**
     * 单个站点文件数量上限
     */
    private int maxFilesPerSite = 120;

    /**
     * 单个站点文件总大小上限（MB），防止 AI 反复生成把磁盘写满
     */
    private int maxTotalSizeMb = 20;

    /**
     * 单个用户可创建的站点数量上限。管理员不受限，用于防止被盗 Token 或提示注入无限建站
     */
    private int maxSitesPerUser = 20;

    /**
     * 单个用户全部站点的磁盘总量上限（MB），按归属汇总，防止多个站点各写满单站上限
     */
    private int maxUserTotalSizeMb = 200;

    /**
     * 是否允许托管的文件类型（小写扩展名，不含点）
     */
    private List<String> allowedExtensions = List.of(
            FileTypes.HTML, FileTypes.HTM, FileTypes.CSS, FileTypes.JS, "mjs", FileTypes.JSON, FileTypes.TXT, FileTypes.XML, FileTypes.SVG,
            FileTypes.MD, FileTypes.CSV, FileTypes.ICO, FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, FileTypes.GIF, FileTypes.WEBP, FileTypes.WOFF, "woff2",
            FileTypes.MP4, FileTypes.WEBM, FileTypes.MP3, FileTypes.OGG, FileTypes.WAV, "ttf", "eot");

    /**
     * 管理端可作为素材上传的二进制类型（小写扩展名），必须是 {@link #allowedExtensions} 的子集
     */
    private List<String> assetExtensions = List.of(
            FileTypes.ICO, FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, FileTypes.GIF, FileTypes.WEBP, FileTypes.WOFF, "woff2",
            FileTypes.MP4, FileTypes.WEBM, FileTypes.MP3, FileTypes.OGG, FileTypes.WAV, "ttf", "eot");

    /**
     * 单个素材大小上限（KB），比文本文件上限宽松，仍受 spring.servlet.multipart 约束
     */
    private int maxAssetSizeKb = 2048;

    /** 单张图片大小上限（KB），AI 工具写入图片时使用 */
    private int maxImageSizeKb = 5120;

    /** 单个视频大小上限（KB） */
    private int maxVideoSizeKb = 20480;

    /** 单个音频大小上限（KB） */
    private int maxAudioSizeKb = 10240;

    /** 单个字体大小上限（KB） */
    private int maxFontSizeKb = 5120;

    /**
     * 同时保持打开的站点数据库连接池上限。每站点一个池，站点数无上限，
     * 不设上限时长时间运行会累积出成千上万个 Hikari 池（每个池至少一条空闲连接与一组线程）
     */
    private int dbMaxPools = 32;

    /**
     * 站点数据库连接池空闲回收时间（分钟）。超过该时间未被借用且没有活动连接的池会被关闭，
     * 下次访问时重新建池（建池只做一次 schema 检查，代价可接受）
     */
    private int dbIdleMinutes = 30;

    /**
     * 图片处理允许的最大像素数（宽 × 高）。小体积文件也可能声明出上亿像素，
     * 解码后按 4 字节/像素占用堆，必须先看尺寸再决定是否解码
     */
    private long maxImagePixels = 40_000_000L;

    /** 图片处理默认质量（1-100） */
    private int defaultImageQuality = 85;

    /**
     * 是否对站点响应注入 CSP sandbox 头（全局默认值，站点可在管理页按站点覆盖）。
     * <p>
     * 站点与管理台同源，开启后站点脚本运行在 opaque origin 中，无法读取管理台 localStorage 凭证，
     * 代价是站点自身不能使用 localStorage/IndexedDB。
     */
    private boolean sandbox = true;

    /**
     * 允许把站点页面嵌进 iframe 的来源（CSP {@code frame-ancestors}）。
     * <p>
     * 默认 {@code 'self'}；管理台前端与后端不同端口时（本地 :3000 访问 :8080 的站点），
     * 需要把管理台地址加进来，否则管理台里的预览 iframe 会被浏览器拒绝渲染。
     */
    private String frameAncestors = "'self'";

    /**
     * 访问码解锁 Cookie 有效期（天）
     */
    private int cookieMaxAgeDays = 7;

    /**
     * 门禁 Cookie 是否加 Secure。生产（HTTPS）必须为 true；
     * 仅纯 HTTP 的内网部署可临时关闭，否则浏览器不会回传 Cookie
     */
    private boolean cookieSecure = true;

    /**
     * 门禁会话签名密钥；为空时复用 JWT 密钥（带域分隔前缀），避免运维多配一份
     */
    private String sessionSecret = "";

    /**
     * 站点静态资源（图片、字体等非 HTML）的缓存时间（秒），0 表示不缓存。
     * HTML 始终 no-cache —— AI 会反复覆写，缓存会造成"改了看不到"
     */
    private int cacheSeconds = 60;

    /**
     * 已删除站点目录的回收位置（相对 {@link #path}），不做物理删除
     */
    private String trashDir = ".trash";

    /**
     * 回收批次保留天数，超期由定时任务物理删除。回收不压缩、不改名，找回时按目录时间戳定位
     */
    private int trashKeepDays = 30;

    /**
     * 站点数据收集（表单入库）总开关。关掉后提交接口一律 404，静态托管不受影响——
     * 这是对外可写的口子，出问题时需要一个不用重新发版就能关掉的阀
     */
    private boolean dataEnabled = true;

    /**
     * 站点数据库目录（相对 {@link #path}），与 .trash/.tmp 同级。
     * 站点标识禁止点号、站点内路径禁止点开头段，所以这个目录天然进不了托管与文件清单
     */
    private String dbDir = ".db";

    /**
     * 单个表单最多存多少行。低频收集够用，主要是给刷提交的兜底
     */
    private int maxRowsPerForm = 5000;

    /**
     * 单站点数据库文件体积上限（MB），超了拒绝写入
     */
    private int maxDbSizeMb = 20;

    /**
     * 同一访客（按 IP 哈希）每小时最多提交多少次，表单未显式声明时的默认值
     */
    private int submitPerHourPerIp = 20;

    /**
     * 整站每小时提交总量上限，防单站点被当成免费问卷靶子
     */
    private int submitPerHourPerSite = 500;

    /**
     * 单字段值的长度硬上限（字符）。表单定义里写更大也不生效，公开接口必须有自己的天花板
     */
    private int maxFieldValueLength = 2000;

    /**
     * 单次提交请求体大小上限（KB）。收表单用不到大文本，这一层是先于解析的护身符
     */
    private int maxSubmitBodyKb = 64;

    public Path siteRoot() {
        return Paths.get(path);
    }

    /**
     * 站点数据库文件：{@code {siteRoot}/.db/{siteKey}.sqlite}，路径只由服务端按站点标识派生
     */
    public Path siteDbFile(String siteKey) {
        return siteRoot().resolve(dbDir).resolve(siteKey + ".sqlite");
    }

    public Path siteDbRoot() {
        return siteRoot().resolve(dbDir);
    }

    public BinaryCategory binaryCategory(String extension) {
        return switch (extension) {
            case FileTypes.ICO, FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, FileTypes.GIF, FileTypes.WEBP -> BinaryCategory.IMAGE;
            case FileTypes.MP4, FileTypes.WEBM -> BinaryCategory.VIDEO;
            case FileTypes.MP3, FileTypes.OGG, FileTypes.WAV -> BinaryCategory.AUDIO;
            case "ttf", "eot", FileTypes.WOFF, "woff2" -> BinaryCategory.FONT;
            default -> null;
        };
    }

    public int maxBinarySizeKb(String extension) {
        BinaryCategory cat = binaryCategory(extension);
        if (cat == null) {
            throw new IllegalArgumentException("非二进制类型: " + extension);
        }
        return switch (cat) {
            case IMAGE -> maxImageSizeKb;
            case VIDEO -> maxVideoSizeKb;
            case AUDIO -> maxAudioSizeKb;
            case FONT -> maxFontSizeKb;
        };
    }

    public enum BinaryCategory {
        IMAGE, VIDEO, AUDIO, FONT
    }

    @PostConstruct
    public void init() {
        try {
            Path root = siteRoot();
            if (Files.notExists(root)) {
                Files.createDirectories(root);
                log.info("站点根目录创建成功: {}", root);
            }
            Path dbRoot = siteDbRoot();
            if (Files.notExists(dbRoot)) {
                Files.createDirectories(dbRoot);
                log.info("站点数据库目录创建成功: {}", dbRoot);
            }
        } catch (IOException e) {
            log.error("初始化站点根目录失败: {}", path, e);
        }
    }
}
