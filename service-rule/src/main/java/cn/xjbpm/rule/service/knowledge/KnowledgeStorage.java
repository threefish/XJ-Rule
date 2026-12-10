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

package cn.xjbpm.rule.service.knowledge;

import cn.xjbpm.rule.properties.RuleProperties;
import cn.xjbpm.rule.utils.FileNameUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 知识库文档的磁盘侧存储。
 * <p>
 * 数据库行是文档的事实来源，磁盘文件是处理产物：上传落盘与事务提交/回滚必须成对，
 * 删除文档时也要把对应文件一起清掉，否则每删一条就永久留下一个再也没人引用的文件。
 * 新文件统一用 {@code {docId}_{原文件名}} 命名，docId 前缀让"按文档找回源文件"不依赖额外列；
 * 老版本用时间戳前缀，只能按原文件名后缀兜底匹配。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeStorage {

    private static final String KNOWLEDGE_DIR = "knowledge";
    private static final int MAX_NAME_LENGTH = 180;

    private final RuleProperties ruleProperties;

    public Path dir(Long knowledgeBaseId) {
        return Paths.get(ruleProperties.getAttachmentPath(), KNOWLEDGE_DIR,
                String.valueOf(knowledgeBaseId)).toAbsolutePath().normalize();
    }

    /**
     * 落盘名：去掉路径分隔符等非法字符，并保留扩展名地截断，避免超出文件系统长度上限
     */
    public String storedName(Long documentId, String originalName) {
        String safe = FileNameUtil.sanitize(originalName);
        if (!StringUtils.hasText(safe)) {
            safe = "document";
        }
        if (safe.length() > MAX_NAME_LENGTH) {
            String extension = FileNameUtil.extension(safe);
            String base = FileNameUtil.baseName(safe);
            int keep = Math.max(1, base.length() - (safe.length() - MAX_NAME_LENGTH));
            safe = base.substring(0, keep) + (extension.isEmpty() ? "" : "." + extension);
        }
        return documentId + "_" + safe;
    }

    /**
     * 找文档对应的源文件。老命名（时间戳前缀）可能对应多份同名文件，
     * 只有"唯一命中且时间戳与文档创建时间基本重合"才认——宁可留一个文件，也不能删到别人的。
     */
    public Optional<Path> findSource(Long knowledgeBaseId, Long documentId, String originalFileName,
                                     LocalDateTime createTime) {
        Path dir = dir(knowledgeBaseId);
        if (!Files.isDirectory(dir) || documentId == null) {
            return Optional.empty();
        }
        List<Path> files;
        try (Stream<Path> stream = Files.list(dir)) {
            files = stream.filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            log.warn("知识库目录读取失败: kbId={}, error={}", knowledgeBaseId, e.getMessage());
            return Optional.empty();
        }
        String prefix = documentId + "_";
        for (Path file : files) {
            if (file.getFileName().toString().startsWith(prefix)) {
                return Optional.of(file);
            }
        }
        if (!StringUtils.hasText(originalFileName) || createTime == null) {
            return Optional.empty();
        }
        List<Path> legacy = files.stream()
                .filter(file -> isLegacyOf(file, originalFileName, createTime))
                .toList();
        return legacy.size() == 1 ? Optional.of(legacy.get(0)) : Optional.empty();
    }

    /**
     * 老命名为 {@code {上传毫秒时间戳}_{原文件名}}：时间戳必须能解析且与文档创建时间同属一小时窗口，
     * 否则就是同名不同文档的另一个文件
     */
    private boolean isLegacyOf(Path file, String originalFileName, LocalDateTime createTime) {
        String name = file.getFileName().toString();
        String suffix = "_" + originalFileName;
        if (!name.endsWith(suffix)) {
            suffix = "_" + FileNameUtil.sanitize(originalFileName);
            if (!name.endsWith(suffix)) {
                return false;
            }
        }
        String stamp = name.substring(0, name.length() - suffix.length());
        try {
            LocalDateTime uploadedAt = LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(Long.parseLong(stamp)), ZoneId.systemDefault());
            return Math.abs(Duration.between(createTime, uploadedAt).toMinutes()) <= 60;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public void deleteSource(Long knowledgeBaseId, Long documentId, String originalFileName,
                             LocalDateTime createTime) {
        findSource(knowledgeBaseId, documentId, originalFileName, createTime)
                .ifPresent(this::deleteQuietly);
    }

    public void deleteQuietly(Path file) {
        try {
            if (Files.deleteIfExists(file)) {
                log.info("知识库文件已清理: {}", file.getFileName());
            }
        } catch (IOException e) {
            log.warn("知识库文件清理失败，留待人工处理: {}, error={}", file, e.getMessage());
        }
    }

    /**
     * 删除整个知识库目录。调用方必须在数据库事务提交后调用，回滚时目录还要用
     */
    public void deleteKnowledgeDir(Long knowledgeBaseId) {
        Path dir = dir(knowledgeBaseId);
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
            log.info("知识库目录已清理: kbId={}", knowledgeBaseId);
        } catch (IOException e) {
            log.warn("知识库目录清理失败，留待人工处理: kbId={}, error={}", knowledgeBaseId, e.getMessage());
        }
    }
}
