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
package cn.xjbpm.rule.common.utils;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.openxml4j.util.ZipSecureFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * OOXML 包（xlsx/docx/pptx）压缩炸弹防护。
 * <p>
 * POI 内置阈值按"本地打开大文件"设计：单条目 4GB、1000 个条目、压缩比 100:1 以内一律放行，
 * 一个 10MB 上传件可以合法展开成约 1GB XML，XSSF 建 DOM 时再放大数倍。
 * 本类在交给 POI 之前按服务端实际用量收紧上限，并以只读随机访问方式打开，
 * 避免 {@code new XSSFWorkbook(InputStream)} 先把所有条目解压进内存。
 */
@Slf4j
public final class OoxmlPackageGuard {

    /** ZIP 条目数上限，正常 xlsx/docx 只有几十到几百个部件 */
    private static final int MAX_ENTRIES = 1000;

    /** 单个条目解压后上限 */
    private static final long MAX_ENTRY_SIZE = 64L * 1024 * 1024;

    /** 整包解压后总量上限，跨条目总量必须在这里兜住 */
    private static final long MAX_TOTAL_SIZE = 256L * 1024 * 1024;

    static {
        // POI 侧阈值同步收紧，覆盖所有经 OPCPackage 读取的路径
        ZipSecureFile.setMaxFileCount(MAX_ENTRIES);
        ZipSecureFile.setMaxEntrySize(MAX_ENTRY_SIZE);
    }

    private OoxmlPackageGuard() {
    }

    /**
     * 校验包体是否可能是压缩炸弹。
     * <p>
     * 中央目录里声明的解压尺寸可以被伪造，所以不能只看声明值：逐个条目实测解压字节数，
     * 超限立即中断，让最坏开销停在上限本身而不是整个炸弹体积。
     *
     * @throws IllegalArgumentException 疑似压缩炸弹或条目超限
     * @throws IOException              文件不可读或不是合法 ZIP
     */
    public static void assertSafe(Path file) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            int entryCount = 0;
            long totalInflated = 0L;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (++entryCount > MAX_ENTRIES) {
                    throw reject(file, "条目数超过 " + MAX_ENTRIES);
                }
                if (entry.isDirectory()) {
                    continue;
                }
                // 声明值只用于提前拒绝，未知（-1，zip64/流式写入）时靠实测兜住
                if (entry.getSize() > MAX_ENTRY_SIZE) {
                    throw reject(file, "条目 " + entry.getName() + " 声明解压后超过 " + mb(MAX_ENTRY_SIZE));
                }
                totalInflated += measure(zip.getInputStream(entry), file, entry.getName(),
                        MAX_ENTRY_SIZE, MAX_TOTAL_SIZE - totalInflated);
            }
        }
    }

    /**
     * 校验后以只读方式打开包体。调用方只需关闭返回的 package（READ 模式下 close 等价于 revert，
     * 且重复 close 是幂等的），文件句柄会随之释放。
     */
    public static OPCPackage openRead(Path file) throws IOException, InvalidFormatException {
        assertSafe(file);
        return OPCPackage.open(file.toFile(), PackageAccess.READ);
    }

    /**
     * 实测解压字节数，超过单条目上限或总量剩余预算时立即中断
     */
    private static long measure(InputStream rawEntry, Path file, String entryName,
                                long entryLimit, long totalRemaining) throws IOException {
        long entryTotal = 0L;
        try (InputStream in = rawEntry) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                entryTotal += read;
                if (entryTotal > entryLimit) {
                    throw reject(file, "条目 " + entryName + " 解压后超过 " + mb(entryLimit));
                }
                if (entryTotal > totalRemaining) {
                    throw reject(file, "解压总量超过 " + mb(MAX_TOTAL_SIZE));
                }
            }
        }
        return entryTotal;
    }

    private static IllegalArgumentException reject(Path file, String reason) {
        log.warn("拒绝疑似压缩炸弹文件: {}, {}", reason, file.getFileName());
        return new IllegalArgumentException("文件疑似压缩炸弹，已拒绝处理: " + reason);
    }

    private static String mb(long bytes) {
        return (bytes / (1024 * 1024)) + "MB";
    }
}
