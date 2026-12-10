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

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.properties.SiteProperties;
import cn.xjbpm.rule.repository.SiteRepository;
import cn.xjbpm.rule.repository.SysUserRepository;
import cn.xjbpm.rule.repository.entity.SiteEntity;
import cn.xjbpm.rule.repository.entity.SysUserEntity;
import cn.xjbpm.rule.utils.FieldUtil;
import cn.xjbpm.rule.vo.SiteVO;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 站点管理服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@AllArgsConstructor
public class SiteService {

    /**
     * siteKey 直接作为目录名与 URL 片段，必须无路径分隔符与点号，天然排除 .trash/.tmp 等保留目录
     */
    private static final Pattern SITE_KEY_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");
    private static final Pattern SLUG_NOISE = Pattern.compile("[^a-z0-9]+");
    private static final String KEY_ALPHABET = "abcdefghijklmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter TRASH_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final SiteRepository siteRepository;
    private final SysUserRepository sysUserRepository;
    private final SiteProperties siteProperties;
    private final FileAccessUrlHelper fileAccessUrlHelper;
    private final SiteDbService siteDbService;
    private final CryptoService cryptoService;

    /**
     * 管理页列表：普通用户强制按归属过滤，管理员看全部并可再按归属关键词筛选
     */
    public Page<SiteEntity> findPage(SiteVO.ListItem query, Pageable pageable) {
        String ownerFilter = UserContext.isAdmin() ? null : UserContext.getUsername();
        if (!UserContext.isAdmin() && !StringUtils.hasText(ownerFilter)) {
            return Page.empty(pageable);
        }
        return findPage(query, pageable, ownerFilter);
    }

    /**
     * 对话工具列表：只返回指定用户名下的站点，管理员在对话中也不例外
     */
    public Page<SiteEntity> findPageOwned(String ownerId, SiteVO.ListItem query, Pageable pageable) {
        if (!StringUtils.hasText(ownerId)) {
            return Page.empty(pageable);
        }
        return findPage(query, pageable, ownerId);
    }

    private Page<SiteEntity> findPage(SiteVO.ListItem query, Pageable pageable, String ownerFilter) {
        Specification<SiteEntity> specification = (root, cq, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (ownerFilter != null) {
                predicates.add(cb.equal(FieldUtil.field(root, SiteEntity::getOwnerId), ownerFilter));
            }
            if (query != null) {
                if (StringUtils.hasText(query.getName())) {
                    predicates.add(cb.like(FieldUtil.field(root, SiteEntity::getName), "%" + query.getName() + "%"));
                }
                if (StringUtils.hasText(query.getSiteKey())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SiteEntity::getSiteKey), query.getSiteKey()));
                }
                if (Objects.nonNull(query.getEnabled())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SiteEntity::getEnabled), query.getEnabled()));
                }
                if (StringUtils.hasText(query.getAccessMode())) {
                    predicates.add(cb.equal(FieldUtil.field(root, SiteEntity::getAccessMode), query.getAccessMode()));
                }
                if (ownerFilter == null && StringUtils.hasText(query.getOwnerId())) {
                    predicates.add(ownerKeywordPredicate(root, cb, query.getOwnerId().trim()));
                }
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        return siteRepository.findAll(specification, pageable);
    }

    /**
     * 管理页按用户名或显示名筛选归属；显示名先解析成用户名，已删除用户仍可用用户名模糊匹配
     */
    private Predicate ownerKeywordPredicate(Root<SiteEntity> root, CriteriaBuilder cb, String keyword) {
        Expression<String> ownerPath = FieldUtil.field(root, SiteEntity::getOwnerId);
        List<String> matched = sysUserRepository
                .findByUsernameContainingIgnoreCaseOrDisplayNameContainingIgnoreCase(keyword, keyword).stream()
                .map(SysUserEntity::getUsername)
                .toList();
        Predicate like = cb.like(ownerPath, "%" + keyword + "%");
        return matched.isEmpty() ? like : cb.or(like, ownerPath.in(matched));
    }

    /**
     * 管理页列表补归属显示名；用户已删除时回落用户名
     */
    public void fillOwnerDisplayNames(List<SiteVO.ListItem> items) {
        Set<String> usernames = items.stream()
                .map(SiteVO.ListItem::getOwnerId)
                .filter(Objects::nonNull)
                .filter(name -> !name.isBlank())
                .collect(Collectors.toSet());
        if (usernames.isEmpty()) {
            return;
        }
        Map<String, String> nameByUsername = sysUserRepository.findByUsernameIn(usernames).stream()
                .collect(Collectors.toMap(SysUserEntity::getUsername,
                        user -> (user.getDisplayName() == null || user.getDisplayName().isBlank())
                                ? user.getUsername() : user.getDisplayName(),
                        (a, b) -> a));
        items.forEach(item -> {
            String ownerId = item.getOwnerId();
            if (ownerId != null) {
                item.setOwnerDisplayName(nameByUsername.getOrDefault(ownerId, ownerId));
            }
        });
    }

    public void fillOwnerDisplayName(SiteVO.Detail detail) {
        if (detail == null || detail.getOwnerId() == null || detail.getOwnerId().isBlank()) {
            return;
        }
        String ownerId = detail.getOwnerId();
        detail.setOwnerDisplayName(sysUserRepository.findByUsername(ownerId)
                .map(user -> (user.getDisplayName() == null || user.getDisplayName().isBlank())
                        ? user.getUsername() : user.getDisplayName())
                .orElse(ownerId));
    }

    public SiteEntity findById(Long id) {
        return siteRepository.findById(id).orElse(null);
    }

    /**
     * 管理端按 id 取站点：管理员可访问全部，普通用户只能访问自己的站点。
     * 越权与不存在同样按 NotFound 处理，避免暴露站点是否存在。
     */
    public SiteEntity findAccessible(Long id) {
        SiteEntity entity = id == null ? null : siteRepository.findById(id).orElse(null);
        if (entity == null || !UserContext.canAccessOwner(entity.getOwnerId())) {
            throw NotFoundException.of("站点");
        }
        return entity;
    }

    /**
     * 对话/自动化只能引用指定用户名下的站点，避免通过 siteIds 注入他人站点信息
     */
    public List<SiteEntity> findAllOwnedById(List<Long> ids, String ownerId) {
        if (ids == null || ids.isEmpty() || !StringUtils.hasText(ownerId)) {
            return List.of();
        }
        return siteRepository.findAllById(ids).stream()
                .filter(site -> ownerId.equals(site.getOwnerId()))
                .toList();
    }

    /**
     * 新建站点前的用户级数量校验。管理员放行但记日志，避免配额挡住运维操作
     */
    private void requireCreateQuota(String ownerId) {
        int limit = siteProperties.getMaxSitesPerUser();
        if (limit <= 0) {
            return;
        }
        long count = siteRepository.countByOwnerId(ownerId);
        if (count < limit) {
            return;
        }
        if (UserContext.isAdmin()) {
            log.warn("管理员建站超出用户配额，已放行: owner={}, count={}, limit={}, operator={}",
                    ownerId, count, limit, UserContext.stamp());
            return;
        }
        throw new IllegalArgumentException("站点数量已达上限（" + limit + "），请删除不再使用的站点");
    }

    /**
     * 用户级总磁盘校验：按归属汇总所有站点已用量，覆盖写时先扣掉被替换文件的体积。
     * 在站点文件锁内调用，和站点级上限一起构成写入前的双重天花板
     */
    public void requireOwnerDiskQuota(SiteEntity site, long incoming, long replaced) {
        int limitMb = siteProperties.getMaxUserTotalSizeMb();
        if (limitMb <= 0) {
            return;
        }
        String ownerId = site.getOwnerId();
        if (!StringUtils.hasText(ownerId)) {
            return;
        }
        long used = siteRepository.sumTotalSizeByOwnerId(ownerId);
        long projected = Math.max(0L, used - replaced) + incoming;
        long limit = limitMb * 1024L * 1024L;
        if (projected <= limit) {
            return;
        }
        if (UserContext.isAdmin()) {
            log.warn("管理员写入超出用户站点配额，已放行: owner={}, siteKey={}, projected={}MB, limit={}MB, operator={}",
                    ownerId, site.getSiteKey(), projected / 1048576d, limitMb, UserContext.stamp());
            return;
        }
        throw new IllegalArgumentException(String.format(
                "该用户站点总大小将达到 %.1fMB，超过上限 %dMB（当前 %.1fMB），请删除无用文件",
                projected / 1048576d, limitMb, used / 1048576d));
    }

    /**
     * 创建时的归属：普通用户只能是本人；管理员可替指定用户建站
     */
    private String resolveOwnerId(String requestedOwnerId) {
        if (!StringUtils.hasText(requestedOwnerId)) {
            return UserContext.stamp();
        }
        if (!UserContext.isAdmin()) {
            log.warn("忽略非管理员的归属指定: operator={}, requestedOwner={}",
                    UserContext.stamp(), requestedOwnerId);
            return UserContext.stamp();
        }
        return requireExistingUser(requestedOwnerId);
    }

    /**
     * 转移归属只认管理员；非管理员提交 ownerId 一律忽略，不改变归属
     */
    private void applyOwnerTransfer(SiteEntity entity, String requestedOwnerId) {
        if (!StringUtils.hasText(requestedOwnerId)) {
            return;
        }
        if (requestedOwnerId.trim().equals(entity.getOwnerId())) {
            return;
        }
        if (!UserContext.isAdmin()) {
            log.warn("忽略非管理员的归属转移: siteId={}, operator={}, requestedOwner={}",
                    entity.getId(), UserContext.stamp(), requestedOwnerId);
            return;
        }
        String target = requireExistingUser(requestedOwnerId);
        String previous = entity.getOwnerId();
        if (target.equals(previous)) {
            return;
        }
        entity.setOwnerId(target);
        log.warn("站点归属转移: id={}, key={}, from={}, to={}, operator={}",
                entity.getId(), entity.getSiteKey(), previous, target, UserContext.stamp());
    }

    private String requireExistingUser(String ownerId) {
        String username = ownerId.trim();
        return sysUserRepository.findByUsernameAndDeletedFalse(username)
                .map(SysUserEntity::getUsername)
                .orElseThrow(() -> new IllegalArgumentException("归属用户不存在或已删除: " + username));
    }

    public Optional<SiteEntity> findByKey(String siteKey) {
        if (siteKey == null || !SITE_KEY_PATTERN.matcher(siteKey).matches()) {
            return Optional.empty();
        }
        return siteRepository.findBySiteKey(siteKey);
    }

    /**
     * 新建站点：落库 + 建目录。
     * <p>
     * 站点标识只由服务端按名称生成，不接受客户端指定：siteKey 同时是公开 URL 片段，
     * 若允许自定义并用“已存在/不合法”提示冲突，普通用户就能借此枚举他人站点。
     * 冲突时追加随机后缀，目录占用也视为冲突（可能是失败建站遗留的目录）。
     */
    public SiteEntity create(SiteVO.Save request, String source) {
        if (!StringUtils.hasText(request.getName())) {
            throw new IllegalArgumentException("站点名称不能为空");
        }
        String siteKey = generateSiteKey(request.getName());
        String ownerId = resolveOwnerId(request.getOwnerId());
        requireCreateQuota(ownerId);
        SiteEntity entity = new SiteEntity();
        entity.setSiteKey(siteKey);
        entity.setName(request.getName());
        entity.setDescription(request.getDescription());
        entity.setEntryPage(SiteEntity.ENTRY_PAGE);
        entity.setAccessMode(normalizeAccessMode(request.getAccessMode()));
        entity.setEnabled(request.getEnabled() != null ? request.getEnabled() : true);
        applySandboxMode(entity, request.getSandboxMode());
        entity.setSource(source);
        entity.setOwnerId(ownerId);
        entity.setCreateSessionId(SessionContext.getSessionId());
        if (SiteEntity.ACCESS_MODE_CODE.equals(entity.getAccessMode())) {
            assignNewAccessCode(entity);
        }
        createSiteDir(entity.getSiteKey());
        try {
            siteRepository.save(entity);
        } catch (RuntimeException e) {
            // 行没落库，刚建的空目录就没有归属了，清掉以免下次同名建站被"目录已存在"挡住
            deleteQuietly(siteDir(entity.getSiteKey()));
            throw e;
        }
        log.info("创建站点: id={}, key={}, name={}, accessMode={}, source={}, owner={}",
                entity.getId(), siteKey, entity.getName(), entity.getAccessMode(), source, entity.getOwnerId());
        return entity;
    }

    /**
     * 编辑站点基础信息（不含访问码本身，访问码走 resetAccessCode）
     */
    public SiteEntity update(SiteVO.Save request) {
        SiteEntity entity = findAccessible(request.getId());
        log.info("更新站点: id={}, key={}", entity.getId(), entity.getSiteKey());
        applyOwnerTransfer(entity, request.getOwnerId());
        if (StringUtils.hasText(request.getName())) {
            entity.setName(request.getName());
        }
        if (request.getDescription() != null) {
            entity.setDescription(request.getDescription());
        }
        if (request.getEnabled() != null) {
            entity.setEnabled(request.getEnabled());
        }
        if (StringUtils.hasText(request.getAccessMode())) {
            applyAccessMode(entity, request.getAccessMode());
        }
        applySandboxMode(entity, request.getSandboxMode());
        siteRepository.save(entity);
        return entity;
    }

    public void toggle(Long id, Boolean enabled) {
        SiteEntity entity = findAccessible(id);
        entity.setEnabled(enabled);
        siteRepository.save(entity);
        if (!Boolean.TRUE.equals(enabled)) {
            // 停用就把连接放掉：Windows 上被打开的 sqlite 文件挪不动，管理员常要手工取库
            siteDbService.close(entity.getSiteKey());
        }
        log.info("切换站点状态: id={}, key={}, enabled={}", id, entity.getSiteKey(), enabled);
    }

    public SiteEntity resetAccessCode(Long id) {
        SiteEntity entity = findAccessible(id);
        if (!SiteEntity.ACCESS_MODE_CODE.equals(entity.getAccessMode())) {
            throw new IllegalArgumentException("该站点为公开访问，无访问码");
        }
        assignNewAccessCode(entity);
        bumpAccessCodeVersion(entity);
        siteRepository.save(entity);
        log.info("重置站点访问码: id={}, key={}", id, entity.getSiteKey());
        return entity;
    }

    /**
     * 删除站点：站点目录与站点数据库一起移入回收，不做物理删除。
     * 磁盘先动、行最后删：任一步失败都要把已移走的目录与库文件搬回原位，
     * 否则会留下"站点还在列表里点进去 404"或"行没了内容还占着回收目录"的半删状态
     */
    public void delete(Long id) {
        SiteEntity entity = findAccessible(id);
        String siteKey = entity.getSiteKey();
        Path originalDir = siteDir(siteKey);
        boolean hasDir = Files.isDirectory(originalDir);
        Path batch = newTrashBatch(siteKey);
        try {
            if (hasDir) {
                Files.createDirectories(batch.getParent());
                Files.move(originalDir, batch);
                log.info("站点目录移入回收: {} -> {}", originalDir, batch);
            }
            siteDbService.trashDb(siteKey, batch.resolve("db"));
            siteRepository.delete(entity);
        } catch (IOException e) {
            restoreFromTrash(siteKey, originalDir, batch, hasDir);
            throw new UncheckedIOException("站点删除失败: " + siteKey, e);
        } catch (RuntimeException e) {
            restoreFromTrash(siteKey, originalDir, batch, hasDir);
            throw e;
        }
        log.info("删除站点: id={}, key={}, name={}", id, siteKey, entity.getName());
    }

    /**
     * 删除失败回滚：库文件搬回 .db 目录，站点目录搬回原位。
     * 回滚本身也可能失败（例如磁盘已不可写），这时代码只能保证日志里留下批次路径供人工恢复
     */
    private void restoreFromTrash(String siteKey, Path originalDir, Path batch, boolean hadDir) {
        try {
            siteDbService.restoreDb(siteKey, batch.resolve("db"));
            Path dbDir = batch.resolve("db");
            if (Files.isDirectory(dbDir)) {
                Files.delete(dbDir);
            }
            if (hadDir && Files.isDirectory(batch)) {
                if (Files.exists(originalDir)) {
                    try (var stream = Files.list(batch)) {
                        for (Path child : stream.toList()) {
                            Files.move(child, originalDir.resolve(child.getFileName()));
                        }
                    }
                    Files.delete(batch);
                } else {
                    Files.move(batch, originalDir);
                }
                log.warn("站点删除失败，目录已搬回原位: siteKey={}", siteKey);
            } else if (!hadDir) {
                // 原本没有站点目录：批次目录只是给库文件用的，搬回后一起收掉
                Files.deleteIfExists(batch);
            }
        } catch (Exception restoreError) {
            log.error("站点删除失败且回滚未完成，需从回收目录人工恢复: siteKey={}, batch={}",
                    siteKey, batch, restoreError);
        }
    }

    public Path siteDir(String siteKey) {
        return siteProperties.siteRoot().resolve(siteKey);
    }

    /**
     * 重新扫描磁盘，回写文件数与体积，保证列表展示与磁盘一致
     */
    public SiteEntity refreshStats(SiteEntity entity) {
        Path dir = siteDir(entity.getSiteKey());
        int count = 0;
        long total = 0L;
        LocalDateTime latest = null;
        if (Files.isDirectory(dir)) {
            try (var stream = Files.walk(dir)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    count++;
                    total += Files.size(file);
                    LocalDateTime modified = LocalDateTime.ofInstant(Files.getLastModifiedTime(file).toInstant(),
                            java.time.ZoneId.systemDefault());
                    if (latest == null || modified.isAfter(latest)) {
                        latest = modified;
                    }
                }
            } catch (IOException e) {
                log.warn("扫描站点目录失败: {}", dir, e);
            }
        }
        entity.setFileCount(count);
        entity.setTotalSize(total);
        entity.setLastWriteTime(latest);
        siteRepository.save(entity);
        return entity;
    }

    /**
     * 写入前读取当前统计值。每次写入都扫一遍磁盘是 O(N²) 的：N 次写入各走一遍全站目录。
     * 统计值由写入路径增量维护，列表/详情页的 {@link #refreshStats} 负责把外部改动（手工拷贝文件等）扫回来
     */
    public SiteStats currentStats(String siteKey) {
        return siteRepository.findBySiteKey(siteKey)
                .map(entity -> new SiteStats(
                        entity.getFileCount() == null ? 0 : entity.getFileCount(),
                        entity.getTotalSize() == null ? 0L : entity.getTotalSize()))
                .orElse(new SiteStats(0, 0L));
    }

    public record SiteStats(int fileCount, long totalSize) {
    }

    /**
     * 写入/删除后的增量统计。按 siteKey 重新取行再叠加，不能用请求开始时加载的旧快照——
     * 那会把并发写入的结果覆盖掉。调用方必须持有该站点的文件锁，同一站点的变更才是串行的
     */
    public void applyFileDelta(String siteKey, int countDelta, long sizeDelta) {
        if (countDelta == 0 && sizeDelta == 0) {
            return;
        }
        siteRepository.findBySiteKey(siteKey).ifPresent(entity -> {
            int count = Math.max(0, (entity.getFileCount() == null ? 0 : entity.getFileCount()) + countDelta);
            long total = Math.max(0L, (entity.getTotalSize() == null ? 0L : entity.getTotalSize()) + sizeDelta);
            entity.setFileCount(count);
            entity.setTotalSize(total);
            entity.setLastWriteTime(LocalDateTime.now());
            siteRepository.save(entity);
        });
    }

    public SiteVO.ListItem toListItem(SiteEntity entity) {
        SiteVO.ListItem item = SiteVO.ListItem.fromEntity(entity);
        if (item != null) {
            item.setUrl(buildAccessUrl(entity));
            item.setAccessCode(plainAccessCode(entity));
        }
        return item;
    }

    public SiteVO.Detail toDetail(SiteEntity entity) {
        SiteVO.Detail detail = SiteVO.Detail.fromEntity(entity);
        if (detail != null) {
            detail.setUrl(buildAccessUrl(entity));
            detail.setAccessCode(plainAccessCode(entity));
        }
        return detail;
    }

    /**
     * 站点访问链接（不带访问码，访问码模式下由用户输入解锁，避免链接本身携带凭据）
     */
    public String buildAccessUrl(SiteEntity entity) {
        return buildFileUrl(entity, "");
    }

    /**
     * 站点内某个文件的完整可访问链接（buildSiteUrl 已以 / 结尾，relPath 直接拼接）
     */
    public String buildFileUrl(SiteEntity entity, String relPath) {
        return fileAccessUrlHelper.buildSiteUrl(entity.getSiteKey())
                + (StringUtils.hasText(relPath) ? relPath : "");
    }

    private void applyAccessMode(SiteEntity entity, String accessMode) {
        String mode = normalizeAccessMode(accessMode);
        entity.setAccessMode(mode);
        if (SiteEntity.ACCESS_MODE_CODE.equals(mode)) {
            if (!StringUtils.hasText(entity.getAccessCodeHash())) {
                assignNewAccessCode(entity);
                bumpAccessCodeVersion(entity);
            }
        } else {
            entity.setAccessCode(null);
            entity.setAccessCodeHash(null);
            bumpAccessCodeVersion(entity);
        }
    }

    /**
     * 轮换访问码版本，使已签发的门禁 Cookie 立即失效
     */
    private void bumpAccessCodeVersion(SiteEntity entity) {
        int current = entity.getAccessCodeVersion() == null ? 0 : entity.getAccessCodeVersion();
        entity.setAccessCodeVersion(current + 1);
    }

    /**
     * 访问码只加密落库并单独保存哈希：明文仅在创建/重置时短时间内存在，
     * 管理页与对话工具展示时再解密
     */
    private void assignNewAccessCode(SiteEntity entity) {
        String code = generateUniqueAccessCode();
        entity.setAccessCode(cryptoService.encrypt(code));
        entity.setAccessCodeHash(SiteEntity.hashAccessCode(code));
    }

    /**
     * 解密访问码供展示；历史明文（本字段纳入加密前写入）由 CryptoService 原样返回。
     * 密钥缺失或轮换错误时只记日志返回 null，不让详情页 500
     */
    public String plainAccessCode(SiteEntity entity) {
        if (entity == null) {
            return null;
        }
        try {
            return cryptoService.decrypt(entity.getAccessCode());
        } catch (RuntimeException e) {
            log.warn("访问码解密失败，详情页不展示访问码: siteKey={}", entity.getSiteKey());
            return null;
        }
    }

    private String generateUniqueAccessCode() {
        for (int i = 0; i < 20; i++) {
            String code = SiteEntity.generateAccessCode();
            if (!siteRepository.existsByAccessCodeHash(SiteEntity.hashAccessCode(code))) {
                return code;
            }
        }
        throw new IllegalStateException("访问码生成失败，请重试");
    }

    /**
     * 建站失败时清理刚建出的目录；清理失败只记日志，下次同标识建站时由存在性检查继续拦住
     */
    private void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            log.warn("站点目录清理失败，请手动删除: {}", dir, e);
        }
    }

    private void createSiteDir(String siteKey) {
        try {
            Path dir = siteDir(siteKey);
            if (Files.exists(dir)) {
                throw new IllegalArgumentException("站点目录已存在，请更换站点标识: " + siteKey);
            }
            Files.createDirectories(dir);
            log.info("站点目录创建: {}", dir);
        } catch (IOException e) {
            throw new UncheckedIOException("创建站点目录失败: " + siteKey, e);
        }
    }

    /**
     * 回收批次目录 {@code {siteRoot}/.trash/{siteKey}/{yyyyMMddHHmmss}}，同秒冲突自动追加序号。
     * 只计算路径不创建目录，由调用方按内容形态决定：整站直接 move 到批次目录，单文件在批次目录内保留相对路径。
     */
    public Path newTrashBatch(String siteKey) {
        Path parent = siteProperties.siteRoot().resolve(siteProperties.getTrashDir()).resolve(siteKey);
        String stamp = LocalDateTime.now().format(TRASH_STAMP);
        Path batch = parent.resolve(stamp);
        for (int seq = 1; Files.exists(batch); seq++) {
            batch = parent.resolve(stamp + "-" + seq);
        }
        return batch;
    }

    public Path trashRoot() {
        return siteProperties.siteRoot().resolve(siteProperties.getTrashDir());
    }

    /**
     * 过期回收批次物理删除。判龄用目录名时间戳而不是 mtime：move 到回收目录会刷新文件时间，
     * 只有批次名可靠。深度限 2，只可能删 {@code .trash} 内部目录，碰不到在用站点目录。
     */
    @Scheduled(cron = "${rule.site.trash-clean-cron:0 30 3 * * ?}")
    public void purgeTrash() {
        Path root = trashRoot();
        if (!Files.isDirectory(root)) {
            return;
        }
        int keepDays = Math.max(1, siteProperties.getTrashKeepDays());
        LocalDateTime deadline = LocalDateTime.now().minusDays(keepDays);
        List<Path> expired = new ArrayList<>();
        try (var stream = Files.walk(root, 2)) {
            stream.filter(Files::isDirectory)
                    .filter(dir -> !dir.equals(root))
                    .forEach(dir -> {
                        LocalDateTime stamp = parseTrashStamp(dir.getFileName().toString());
                        if (stamp != null && stamp.isBefore(deadline)) {
                            expired.add(dir);
                        }
                    });
        } catch (IOException e) {
            log.error("站点回收目录遍历失败: {}", root, e);
            return;
        }
        int purged = 0;
        long freed = 0L;
        for (Path dir : expired) {
            long size = dirSize(dir);
            if (deleteRecursively(dir)) {
                purged++;
                freed += size;
            }
        }
        if (purged > 0) {
            log.info("站点回收清理完成: 批次={}, 释放={}KB, 保留天数={}, 截止={}",
                    purged, freed / 1024, keepDays, deadline);
        }
    }

    /**
     * 批次名兼容 {@code yyyyMMddHHmmss}、{@code yyyyMMddHHmmss-序号} 以及更早的 {@code {siteKey}-yyyyMMddHHmmss}；
     * 解析不出时间戳的目录（如站点标识层）返回 null，不会被清理
     */
    private LocalDateTime parseTrashStamp(String dirName) {
        if (dirName == null || dirName.length() < 14) {
            return null;
        }
        LocalDateTime stamp = tryTrashStamp(dirName.substring(0, 14));
        if (stamp != null) {
            return stamp;
        }
        int tail = dirName.length() - 14;
        return tail > 0 && dirName.charAt(tail - 1) == '-' ? tryTrashStamp(dirName.substring(tail)) : null;
    }

    private LocalDateTime tryTrashStamp(String text) {
        try {
            return LocalDateTime.parse(text, TRASH_STAMP);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private long dirSize(Path dir) {
        try (var stream = Files.walk(dir)) {
            long total = 0L;
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                total += Files.size(file);
            }
            return total;
        } catch (IOException e) {
            return 0L;
        }
    }

    private boolean deleteRecursively(Path dir) {
        try (var stream = Files.walk(dir)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
            log.info("站点回收批次已清理: {}", dir);
            return true;
        } catch (IOException e) {
            log.warn("站点回收批次删除失败，留待下次清理: {}", dir, e);
            return false;
        }
    }

    /**
     * 隔离策略三态指令：INHERIT 清空站点级覆盖、ON/OFF 固定；不传则保持原值不变，
     * 这样 AI 的 update_site 缺省该字段时不会覆盖管理员的设置。
     * <p>
     * 站点与管理台同源，关闭 sandbox 等于把用户页面提升为同源任意脚本（可读取管理台 Token），
     * 因此只允许管理员显式关闭；普通用户与后台任务一律拒绝，避免形成提权链。
     */
    private void applySandboxMode(SiteEntity entity, String sandboxMode) {
        if (!StringUtils.hasText(sandboxMode)) {
            return;
        }
        String mode = sandboxMode.trim().toUpperCase();
        if (SiteEntity.SANDBOX_INHERIT.equals(mode)) {
            entity.setSandboxEnabled(null);
        } else if (SiteEntity.SANDBOX_ON.equals(mode)) {
            entity.setSandboxEnabled(true);
        } else if (SiteEntity.SANDBOX_OFF.equals(mode)) {
            if (!UserContext.isAdmin()) {
                log.warn("拒绝关闭站点隔离: siteKey={}, operator={}, role={}", entity.getSiteKey(),
                        UserContext.stamp(), UserContext.current() == null ? "none" : UserContext.current().roleCode());
                throw new IllegalArgumentException("只有管理员可以关闭站点隔离（sandbox），普通用户仅允许 INHERIT / ON");
            }
            entity.setSandboxEnabled(false);
            log.warn("管理员关闭站点隔离，站点脚本将获得同源权限: siteKey={}, operator={}",
                    entity.getSiteKey(), UserContext.stamp());
        } else {
            throw new IllegalArgumentException("隔离策略不合法，可选 INHERIT / ON / OFF: " + sandboxMode);
        }
        log.info("站点隔离策略: key={}, mode={}, override={}", entity.getSiteKey(), mode, entity.getSandboxEnabled());
    }

    private String normalizeAccessMode(String accessMode) {
        if (!StringUtils.hasText(accessMode)) {
            return SiteEntity.ACCESS_MODE_PUBLIC;
        }
        String mode = accessMode.trim().toUpperCase();
        if (!SiteEntity.ACCESS_MODE_PUBLIC.equals(mode) && !SiteEntity.ACCESS_MODE_CODE.equals(mode)) {
            throw new IllegalArgumentException("访问模式不合法: " + accessMode);
        }
        return mode;
    }

    /**
     * 由名称生成可用的站点标识：优先用 slug，被占用（已有行或目录）时追加随机后缀，
     * 名称无法转成合法 slug（如纯中文）时直接用随机标识。调用方不再暴露“已存在”这类可枚举提示
     */
    private String generateSiteKey(String name) {
        String slug = slugOf(name);
        if (slug != null && available(slug)) {
            return slug;
        }
        for (int i = 0; i < 20; i++) {
            String candidate = (slug == null ? "site" : slug) + "-" + randomSuffix();
            if (available(candidate)) {
                return candidate;
            }
        }
        // 极端情况下随机后缀也连续撞上，退化为纯随机标识
        for (int i = 0; i < 20; i++) {
            String candidate = "site-" + randomSuffix(10);
            if (available(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("站点标识生成失败，请重试");
    }

    /**
     * 名称转 slug；不足两个字符或含无法映射的字符时返回 null，由随机标识兜底
     */
    private String slugOf(String name) {
        String slug = SLUG_NOISE.matcher(name == null ? "" : name.toLowerCase()).replaceAll("-");
        slug = slug.replaceAll("-{2,}", "-").replaceAll("^-|-$", "");
        if (slug.length() > 40) {
            slug = slug.substring(0, 40).replaceAll("-$", "");
        }
        return slug.length() >= 2 && SITE_KEY_PATTERN.matcher(slug).matches() ? slug : null;
    }

    private boolean available(String siteKey) {
        return SITE_KEY_PATTERN.matcher(siteKey).matches()
                && !siteRepository.existsBySiteKey(siteKey)
                && !Files.exists(siteDir(siteKey));
    }

    private String randomSuffix() {
        return randomSuffix(4);
    }

    private String randomSuffix(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(KEY_ALPHABET.charAt(RANDOM.nextInt(KEY_ALPHABET.length())));
        }
        return sb.toString();
    }
}
