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

import cn.xjbpm.rule.constant.FileTypes;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.utils.FileNameUtil;
import cn.xjbpm.rule.vo.SiteVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 站点文件读写服务
 * <p>
 * 磁盘 {@code {sitePath}/{siteKey}/} 是站点内容的唯一真源，本服务负责全部路径校验：
 * 相对路径、无隐藏段、扩展名白名单、单文件大小/数量/站点总量上限，写入使用临时文件 + 原子移动，
 * 同站点写入串行化，避免并发覆写。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SiteFileService {

    /**
     * 允许写入的文本类扩展名
     */
    private static final Set<String> WRITABLE_EXTENSIONS = Set.of(
            FileTypes.HTML, FileTypes.HTM, FileTypes.CSS, FileTypes.JS, "mjs", FileTypes.JSON, FileTypes.TXT, FileTypes.XML, FileTypes.SVG, FileTypes.MD, FileTypes.CSV);

    /**
     * 允许通过 AI 工具写入的二进制扩展名（图片/视频/音频/字体）
     */
    private static final Set<String> BINARY_WRITABLE_EXTENSIONS = Set.of(
            FileTypes.ICO, FileTypes.PNG, FileTypes.JPG, FileTypes.JPEG, FileTypes.GIF, FileTypes.WEBP,
            FileTypes.MP4, FileTypes.WEBM, FileTypes.MP3, FileTypes.OGG, FileTypes.WAV,
            "ttf", "eot", FileTypes.WOFF, "woff2");

    private static final int MAX_PATH_LENGTH = 200;
    private static final int DEFAULT_READ_MAX_BYTES = 100 * 1024;
    /**
     * 管理端上传素材的统一落点，便于告诉智能助手"图片在 assets/xxx.png"
     */
    private static final String ASSET_DIR = "assets";

    private final SiteProperties siteProperties;
    private final SiteService siteService;
    private final SiteImageProcessor imageProcessor;

    private final ConcurrentHashMap<String, ReentrantLock> siteLocks = new ConcurrentHashMap<>();

    /**
     * 写入（覆盖）站点内文本文件，返回相对路径与字节数
     */
    public SiteVO.FileItem write(SiteEntity site, String relPath, String content) {
        return write(site, relPath, content, null);
    }

    /**
     * 带基线的写入。lastModifiedMillis 是编辑器读取文件时拿到的磁盘时间，为空表示不做冲突检查（AI 工具）。
     * 站点目录由人和 AI 共用，少了这次比对，人工一次保存会静默盖掉 AI 刚生成的页面；
     * 反过来 AI 不带基线是有意的——它总要先 read_site_file 再整文件覆写，拦它只会让对话卡住
     */
    public SiteVO.FileItem write(SiteEntity site, String relPath, String content, Long lastModifiedMillis) {
        if (content == null) {
            throw new IllegalArgumentException("文件内容不能为空");
        }
        Path target = resolve(site, relPath);
        String extension = requireWritableExtension(target);
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > siteProperties.getMaxFileSizeKb() * 1024L) {
            throw new IllegalArgumentException("文件大小 " + bytes.length / 1024 + "KB 超过上限 "
                    + siteProperties.getMaxFileSizeKb() + "KB: " + relPath);
        }
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            SiteService.SiteStats stats = siteService.currentStats(site.getSiteKey());
            boolean exists = Files.exists(target);
            if (exists) {
                requireNotChangedSince(target, lastModifiedMillis, relPath);
            } else if (stats.fileCount() >= siteProperties.getMaxFilesPerSite()) {
                throw new IllegalArgumentException("站点文件数已达上限 " + siteProperties.getMaxFilesPerSite() + "，请先删除无用文件");
            }
            long replaced = exists ? fileSize(target) : 0L;
            requireTotalSizeHeadroom(stats, bytes.length, replaced);
            siteService.requireOwnerDiskQuota(site, bytes.length, replaced);
            try {
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Path tmp = writeTemp(site, bytes);
                moveIntoPlace(tmp, target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点文件写入失败: " + relPath, e);
            }
            updateStats(site, exists ? 0 : 1, bytes.length - replaced);
            log.info("站点文件写入: siteKey={}, path={}, size={}, mode={}", site.getSiteKey(), relPath, bytes.length,
                    exists ? "overwrite" : "create");
            SiteVO.FileItem item = new SiteVO.FileItem();
            item.setPath(normalizeRelative(site, target));
            item.setFileName(target.getFileName().toString());
            item.setExtension(extension);
            item.setSize((long) bytes.length);
            item.setLastModified(LocalDateTime.now());
            // 回写磁盘真实时间：编辑器保存后要拿它当新基线，用客户端时间或秒级时间都会造成下一次保存误判冲突
            item.setLastModifiedMillis(fileModifiedMillis(target));
            return item;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 上传二进制素材到站点 {@code assets/} 目录。同名自动追加序号，绝不覆盖既有文件。
     */
    public SiteVO.FileItem writeAsset(SiteEntity site, String originalName, byte[] bytes) {
        return writeAsset(site, originalName, bytes, null);
    }

    /**
     * 上传二进制素材。{@code dir} 为空时固定落 {@code assets/}（AI 路径依赖这个约定，人能直接说"图片在 assets/xxx.png"）；
     * 管理端文件树可以指定当前目录。同名自动追加序号，绝不覆盖既有文件。
     */
    public SiteVO.FileItem writeAsset(SiteEntity site, String originalName, byte[] bytes, String dir) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("素材内容为空");
        }
        String clean = FileNameUtil.sanitize(originalName);
        String extension = FileNameUtil.extension(clean);
        if (extension.isEmpty()) {
            throw new IllegalArgumentException("素材必须带扩展名: " + originalName);
        }
        if (!siteProperties.getAssetExtensions().contains(extension)
                || !siteProperties.getAllowedExtensions().contains(extension)) {
            throw new IllegalArgumentException("不支持的素材类型: " + extension + "，可上传类型: "
                    + siteProperties.getAssetExtensions());
        }
        if (bytes.length > siteProperties.getMaxAssetSizeKb() * 1024L) {
            throw new IllegalArgumentException("素材大小 " + bytes.length / 1024 + "KB 超过上限 "
                    + siteProperties.getMaxAssetSizeKb() + "KB: " + originalName);
        }
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            SiteService.SiteStats stats = siteService.currentStats(site.getSiteKey());
            if (stats.fileCount() >= siteProperties.getMaxFilesPerSite()) {
                throw new IllegalArgumentException("站点文件数已达上限 " + siteProperties.getMaxFilesPerSite() + "，请先删除无用文件");
            }
            requireTotalSizeHeadroom(stats, bytes.length, 0L);
            siteService.requireOwnerDiskQuota(site, bytes.length, 0L);
            Path dirPath = resolve(site, dir == null || dir.isBlank() ? ASSET_DIR : dir);
            if (Files.exists(dirPath) && !Files.isDirectory(dirPath)) {
                throw new IllegalArgumentException("上传目标不是目录: " + dir);
            }
            Path target;
            try {
                Files.createDirectories(dirPath);
                String base = FileNameUtil.baseName(clean);
                base = base.isEmpty() ? "asset" : (base.length() > 60 ? base.substring(0, 60) : base);
                target = uniqueTarget(dirPath, base, extension);
                moveIntoPlace(writeTemp(site, bytes), target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点素材上传失败: " + originalName, e);
            }
            updateStats(site, 1, bytes.length);
            String relative = normalizeRelative(site, target);
            log.info("站点素材上传: siteKey={}, path={}, size={}", site.getSiteKey(), relative, bytes.length);
            SiteVO.FileItem item = new SiteVO.FileItem();
            item.setPath(relative);
            item.setFileName(target.getFileName().toString());
            item.setExtension(extension);
            item.setSize((long) bytes.length);
            item.setLastModified(LocalDateTime.now());
            return item;
        } finally {
            lock.unlock();
        }
    }

    /**
     * AI 工具写入二进制文件（图片/视频/音频/字体）。
     * 图片类型可选处理（缩放/裁剪/压缩），视频/音频/字体原样存储。
     * 与 write() 共享锁、原子写入、总量校验等安全机制。
     */
    public SiteVO.FileItem writeBinary(SiteEntity site, String relPath, byte[] bytes, ImageOptions imageOptions) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("文件内容为空");
        }
        Path target = resolve(site, relPath);
        String extension = requireBinaryWritableExtension(target);

        byte[] finalBytes = bytes;
        if (siteProperties.binaryCategory(extension) == SiteProperties.BinaryCategory.IMAGE
                && imageOptions != null && !imageOptions.isNoOp()) {
            finalBytes = imageProcessor.process(bytes, extension, imageOptions,
                    siteProperties.getDefaultImageQuality());
            log.info("图片处理: path={}, 原始={}KB, 处理后={}KB", relPath, bytes.length / 1024, finalBytes.length / 1024);
        }

        int maxKb = siteProperties.maxBinarySizeKb(extension);
        if (finalBytes.length > maxKb * 1024L) {
            throw new IllegalArgumentException("文件大小 " + finalBytes.length / 1024 + "KB 超过"
                    + extension + "类型上限 " + maxKb + "KB: " + relPath);
        }

        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            SiteService.SiteStats stats = siteService.currentStats(site.getSiteKey());
            boolean exists = Files.exists(target);
            if (!exists && stats.fileCount() >= siteProperties.getMaxFilesPerSite()) {
                throw new IllegalArgumentException("站点文件数已达上限 " + siteProperties.getMaxFilesPerSite() + "，请先删除无用文件");
            }
            long replaced = exists ? fileSize(target) : 0L;
            requireTotalSizeHeadroom(stats, finalBytes.length, replaced);
            siteService.requireOwnerDiskQuota(site, finalBytes.length, replaced);
            try {
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Path tmp = writeTemp(site, finalBytes);
                moveIntoPlace(tmp, target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点二进制文件写入失败: " + relPath, e);
            }
            updateStats(site, exists ? 0 : 1, finalBytes.length - replaced);
            log.info("站点二进制文件写入: siteKey={}, path={}, size={}, processed={}",
                    site.getSiteKey(), relPath, finalBytes.length, finalBytes.length != bytes.length);
            SiteVO.FileItem item = new SiteVO.FileItem();
            item.setPath(normalizeRelative(site, target));
            item.setFileName(target.getFileName().toString());
            item.setExtension(extension);
            item.setSize((long) finalBytes.length);
            item.setLastModified(LocalDateTime.now());
            item.setLastModifiedMillis(fileModifiedMillis(target));
            return item;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 读取站点内文本文件，超限截断
     */
    public SiteVO.FileContent read(SiteEntity site, String relPath, Integer maxBytes) {
        Path target = resolve(site, relPath);
        requireWritableExtension(target);
        if (!Files.isRegularFile(target)) {
            throw new IllegalArgumentException("文件不存在: " + relPath);
        }
        int limit = maxBytes != null && maxBytes > 0 ? maxBytes : DEFAULT_READ_MAX_BYTES;
        try {
            long size = Files.size(target);
            String content = Files.readString(target, StandardCharsets.UTF_8);
            SiteVO.FileContent result = new SiteVO.FileContent();
            result.setPath(normalizeRelative(site, target));
            result.setSize(size);
            result.setLastModifiedMillis(Files.getLastModifiedTime(target).toMillis());
            if (content.length() > limit) {
                result.setContent(content.substring(0, limit));
                result.setTruncated(true);
            } else {
                result.setContent(content);
                result.setTruncated(false);
            }
            log.info("站点文件读取: siteKey={}, path={}, size={}, truncated={}", site.getSiteKey(), relPath, size,
                    result.getTruncated());
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("站点文件读取失败: " + relPath, e);
        }
    }

    /**
     * 扫描站点目录，返回文件清单（按路径排序）
     */
    public List<SiteVO.FileItem> list(SiteEntity site) {
        return list(site, false);
    }

    /**
     * includeDirs 为真时额外带出目录节点，供文件编辑器建树。默认关：
     * AI 的 list_site_files 与管理台抽屉都按"文件清单"理解结果，
     * 目录混进去会让体积求和拿到 null，也会让"文件数"虚高
     */
    public List<SiteVO.FileItem> list(SiteEntity site, boolean includeDirs) {
        Path dir = siteService.siteDir(site.getSiteKey());
        List<SiteVO.FileItem> items = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return items;
        }
        try (var stream = Files.walk(dir)) {
            for (Path node : stream.toList()) {
                if (node.equals(dir)) {
                    continue;
                }
                boolean directory = Files.isDirectory(node);
                if (directory && !includeDirs) {
                    continue;
                }
                SiteVO.FileItem item = new SiteVO.FileItem();
                item.setPath(normalizeRelative(site, node));
                item.setFileName(node.getFileName().toString());
                item.setDirectory(directory);
                if (!directory) {
                    item.setExtension(extensionOf(node.getFileName().toString()));
                    item.setSize(Files.size(node));
                    item.setLastModified(LocalDateTime.ofInstant(Files.getLastModifiedTime(node).toInstant(), ZoneId.systemDefault()));
                }
                items.add(item);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("站点文件清单扫描失败", e);
        }
        items.sort(Comparator.comparing(SiteVO.FileItem::getPath));
        return items;
    }

    /**
     * 删除站点内单个文件：移入回收批次目录并保留相对路径，不做物理删除
     */
    public void delete(SiteEntity site, String relPath) {
        Path target = resolve(site, relPath);
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            if (!Files.isRegularFile(target)) {
                throw new IllegalArgumentException("文件不存在: " + relPath);
            }
            String relative = normalizeRelative(site, target);
            requireEntryFree(site, relative, "删除");
            long removedSize = fileSize(target);
            try {
                Path batch = siteService.newTrashBatch(site.getSiteKey());
                Path destination = batch.resolve(relative);
                Files.createDirectories(destination.getParent());
                Files.move(target, destination);
                log.info("站点文件删除: siteKey={}, path={} -> {}", site.getSiteKey(), relative, destination);
            } catch (IOException e) {
                throw new UncheckedIOException("站点文件删除失败: " + relPath, e);
            }
            updateStats(site, -1, -removedSize);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 重命名或移动，文件与目录共用，target 是站点内新相对路径。
     * 目标已存在一律拒绝（改名绝不是覆盖）、目录不能移进自己里面、
     * 文件改名后仍要落在托管类型内、入口页所在节点不许动——分享出去的链接不能因为一次重命名失效
     */
    public SiteVO.FileItem move(SiteEntity site, String fromPath, String toPath, Long lastModifiedMillis) {
        Path source = resolve(site, fromPath);
        Path target = resolve(site, toPath);
        boolean sourceIsDir = Files.isDirectory(source);
        if (!sourceIsDir && !Files.isRegularFile(source)) {
            throw new IllegalArgumentException("文件不存在: " + fromPath);
        }
        if (source.equals(target)) {
            throw new IllegalArgumentException("新路径与原路径相同: " + fromPath);
        }
        if (sourceIsDir && target.startsWith(source)) {
            throw new IllegalArgumentException("目录不能移动到它自己里面: " + fromPath);
        }
        if (!sourceIsDir) {
            requireHostableExtension(target);
        }
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            requireEntryFree(site, normalizeRelative(site, source), "重命名或移动");
            if (Files.exists(target)) {
                throw new IllegalArgumentException("目标已存在，不会覆盖: " + toPath
                        + (target.toString().equalsIgnoreCase(source.toString()) ? "（文件名不区分大小写，只改大小写也算重名）" : ""));
            }
            if (!sourceIsDir) {
                requireNotChangedSince(source, lastModifiedMillis, fromPath);
            }
            try {
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.move(source, target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点移动失败: " + fromPath + " -> " + toPath, e);
            }
            log.info("站点移动: siteKey={}, {} -> {}, type={}", site.getSiteKey(), fromPath, toPath, sourceIsDir ? "dir" : "file");

            SiteVO.FileItem item = new SiteVO.FileItem();
            item.setPath(normalizeRelative(site, target));
            item.setFileName(target.getFileName().toString());
            item.setDirectory(sourceIsDir);
            if (!sourceIsDir) {
                item.setExtension(extensionOf(target.getFileName().toString()));
                item.setSize(fileSize(target));
                item.setLastModifiedMillis(fileModifiedMillis(target));
            }
            return item;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 建目录。空目录不入库也不进体积统计，它只是让人先把结构摆好再写文件
     */
    public void createDir(SiteEntity site, String dirPath) {
        Path target = resolve(site, dirPath);
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            if (Files.exists(target)) {
                if (Files.isDirectory(target)) {
                    return;
                }
                throw new IllegalArgumentException("同名文件已存在: " + dirPath);
            }
            try {
                Files.createDirectories(target);
            } catch (IOException e) {
                throw new UncheckedIOException("站点目录创建失败: " + dirPath, e);
            }
            log.info("站点目录创建: siteKey={}, path={}", site.getSiteKey(), dirPath);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 删除目录：整棵子树移入回收批次并保留相对路径，到期由清理任务物理删除。
     * 只给管理台用——AI 的 delete_site_file 只能删单文件，删整棵子树的影响面不该交给模型
     */
    public void deleteDir(SiteEntity site, String dirPath) {
        Path siteRoot = siteService.siteDir(site.getSiteKey()).normalize();
        Path target = resolve(site, dirPath);
        if (target.equals(siteRoot)) {
            throw new IllegalArgumentException("不能删除站点根目录");
        }
        if (!Files.isDirectory(target)) {
            throw new IllegalArgumentException("目录不存在: " + dirPath);
        }
        requireEntryFree(site, normalizeRelative(site, target), "删除");
        ReentrantLock lock = siteLocks.computeIfAbsent(site.getSiteKey(), k -> new ReentrantLock());
        lock.lock();
        try {
            String relative = normalizeRelative(site, target);
            SubtreeStats removed = summarize(target);
            try {
                Path batch = siteService.newTrashBatch(site.getSiteKey());
                Path destination = batch.resolve(relative);
                Files.createDirectories(destination.getParent());
                Files.move(target, destination);
                log.info("站点目录删除: siteKey={}, path={} -> {}", site.getSiteKey(), relative, destination);
            } catch (IOException e) {
                throw new UncheckedIOException("站点目录删除失败: " + dirPath, e);
            }
            updateStats(site, -removed.files(), -removed.bytes());
        } finally {
            lock.unlock();
        }
    }

    /**
     * 入口文件是否存在，供访问链路给出明确提示
     */
    public boolean entryPageExists(SiteEntity site) {
        Path dir = siteService.siteDir(site.getSiteKey());
        Path entry = dir.resolve(site.getEntryPage()).normalize();
        return Files.isRegularFile(entry) && entry.startsWith(dir);
    }

    /**
     * 把 URL 中剩余路径解析为站点内绝对路径；不允许越界，供访问链路使用
     */
    public Path resolveForRead(SiteEntity site, String relPath) {
        return resolve(site, relPath);
    }

    private Path resolve(SiteEntity site, String relPath) {
        if (relPath == null || relPath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        String path = relPath.trim().replace('\\', '/');
        if (path.length() > MAX_PATH_LENGTH) {
            throw new IllegalArgumentException("文件路径过长");
        }
        path = path.replaceAll("^/+", "");
        String[] segments = path.split("/");
        for (String segment : segments) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || segment.startsWith(".")) {
                throw new IllegalArgumentException("文件路径不合法（禁止绝对路径、空段与隐藏文件/目录）: " + relPath);
            }
            if (segment.indexOf('\u0000') >= 0 || segment.contains(":")) {
                throw new IllegalArgumentException("文件路径含非法字符: " + relPath);
            }
        }
        Path siteRoot = siteService.siteDir(site.getSiteKey()).normalize();
        Path target = siteRoot.resolve(path).normalize();
        if (!target.startsWith(siteRoot)) {
            throw new IllegalArgumentException("文件路径越出站点目录: " + relPath);
        }
        return target;
    }

    /**
     * 编辑器基线校验：磁盘比读取时新就说明有人（多半是 AI）先写过，
     * 直接拒绝而不是合并，让前端重新载入——静默覆盖整页生成的结果是没法恢复的
     */
    private void requireNotChangedSince(Path target, Long lastModifiedMillis, String relPath) {
        if (lastModifiedMillis == null) {
            return;
        }
        long actual;
        try {
            actual = Files.getLastModifiedTime(target).toMillis();
        } catch (IOException e) {
            throw new UncheckedIOException("站点文件时间读取失败: " + relPath, e);
        }
        if (actual > lastModifiedMillis) {
            throw new IllegalArgumentException("文件在你打开之后被修改过（可能是智能助手刚写过），请重新载入再保存: " + relPath);
        }
    }

    /**
     * 入口页所在节点不能删也不能挪：删掉或改名后原访问地址直接 404，
     * 而发现问题的人会以为是站点挂了，不是入口被改了。
     * relPath 可能是文件也可能是目录，所以"相等或位于其下"一并判断
     */
    private void requireEntryFree(SiteEntity site, String relPath, String action) {
        String entry = site.getEntryPage();
        if (entry == null || entry.isBlank()) {
            return;
        }
        String normalized = entry.replace('\\', '/');
        if (normalized.equals(relPath) || normalized.startsWith(relPath + "/")) {
            throw new IllegalArgumentException("入口文件 " + entry + (entry.equals(relPath) ? " 就是 " + relPath : " 位于 " + relPath + " 之内")
                    + "，" + action + "会让站点无法访问");
        }
    }

    /**
     * 站点总量上限校验。覆盖写时先扣掉被替换文件的体积，避免"改小也让步"的误报；
     * 已用量取写入前读到的数据库统计值，写完后由 {@link SiteService#applyFileDelta} 回写
     */
    private void requireTotalSizeHeadroom(SiteService.SiteStats stats, long incoming, long replaced) {
        int limitMb = siteProperties.getMaxTotalSizeMb();
        if (limitMb <= 0) {
            return;
        }
        long used = stats.totalSize();
        long projected = used - replaced + incoming;
        if (projected > limitMb * 1024d * 1024d) {
            throw new IllegalArgumentException(String.format(
                    "站点总大小将达到 %.1fMB，超过上限 %dMB（当前 %.1fMB），请删除无用文件",
                    projected / 1048576d, limitMb, used / 1048576d));
        }
    }

    /**
     * 增量统计写库失败时按磁盘重扫兜底。磁盘是唯一真源、统计值只是缓存：
     * 文件已经落盘/移走，再回滚磁盘才是真丢内容，所以这里宁可多扫一次目录
     */
    private void updateStats(SiteEntity site, int countDelta, long sizeDelta) {
        try {
            siteService.applyFileDelta(site.getSiteKey(), countDelta, sizeDelta);
        } catch (RuntimeException e) {
            log.error("站点统计增量更新失败，改为按磁盘重扫: siteKey={}", site.getSiteKey(), e);
            try {
                siteService.refreshStats(site);
            } catch (RuntimeException retryError) {
                log.error("站点统计重扫失败，列表页下次访问会再次刷新: siteKey={}", site.getSiteKey(), retryError);
            }
        }
    }

    private long fileSize(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.size(file) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    private long fileModifiedMillis(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private String requireWritableExtension(Path target) {
        String extension = extensionOf(target.getFileName().toString());
        if (extension.isEmpty()) {
            throw new IllegalArgumentException("文件必须带扩展名: " + target.getFileName());
        }
        if (!WRITABLE_EXTENSIONS.contains(extension) || !siteProperties.getAllowedExtensions().contains(extension)) {
            throw new IllegalArgumentException("不支持的文件类型: " + extension + "，可写类型: " + WRITABLE_EXTENSIONS);
        }
        return extension;
    }

    private String requireBinaryWritableExtension(Path target) {
        String extension = extensionOf(target.getFileName().toString());
        if (extension.isEmpty()) {
            throw new IllegalArgumentException("文件必须带扩展名: " + target.getFileName());
        }
        if (!BINARY_WRITABLE_EXTENSIONS.contains(extension) || !siteProperties.getAllowedExtensions().contains(extension)) {
            throw new IllegalArgumentException("不支持的二进制文件类型: " + extension
                    + "，可写类型: " + BINARY_WRITABLE_EXTENSIONS);
        }
        return extension;
    }

    /**
     * 改名/移动只改路径不改内容，图片这类素材也该能整理，所以按托管白名单校验而不是可写白名单。
     * 拦住的仍然是真正危险的那一步：把文件改成 php、exe 之类站点根本不托管的类型
     */
    private String requireHostableExtension(Path target) {
        String extension = extensionOf(target.getFileName().toString());
        if (extension.isEmpty()) {
            throw new IllegalArgumentException("文件必须带扩展名: " + target.getFileName());
        }
        if (!siteProperties.getAllowedExtensions().contains(extension)) {
            throw new IllegalArgumentException("站点不托管该类型: " + extension + "，可托管类型: "
                    + siteProperties.getAllowedExtensions());
        }
        return extension;
    }

    /**
     * 同目录同名时追加 -1、-2…，保证永不覆盖既有文件
     */
    private Path uniqueTarget(Path dir, String base, String extension) {
        Path target = dir.resolve(base + "." + extension);
        for (int seq = 1; Files.exists(target); seq++) {
            target = dir.resolve(base + "-" + seq + "." + extension);
        }
        return target;
    }

    private Path writeTemp(SiteEntity site, byte[] bytes) throws IOException {
        Path tmpRoot = siteProperties.siteRoot().resolve(".tmp").resolve(site.getSiteKey());
        Files.createDirectories(tmpRoot);
        Path tmp = tmpRoot.resolve(UUID.randomUUID().toString().replace("-", "") + ".tmp");
        Files.write(tmp, bytes);
        return tmp;
    }

    private void moveIntoPlace(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * 统计一棵子树的文件数与字节数，只用在删除目录时——删除后这些文件就不在了，必须提前算出来
     */
    private SubtreeStats summarize(Path dir) {
        int files = 0;
        long bytes = 0L;
        try (var stream = Files.walk(dir)) {
            for (Path node : stream.filter(Files::isRegularFile).toList()) {
                files++;
                bytes += fileSize(node);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("站点目录统计失败: " + dir, e);
        }
        return new SubtreeStats(files, bytes);
    }

    private record SubtreeStats(int files, long bytes) {
    }

    private String normalizeRelative(SiteEntity site, Path file) {
        return siteService.siteDir(site.getSiteKey()).normalize().relativize(file).toString().replace('\\', '/');
    }

    private String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase();
    }
}
