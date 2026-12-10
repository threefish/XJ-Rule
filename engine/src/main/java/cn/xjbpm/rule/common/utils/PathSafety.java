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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 路径安全工具：所有“用户/表达式可控路径 + 固定根目录”的组合都必须经过这里。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class PathSafety {

    private PathSafety() {
    }

    /**
     * 解析相对路径并保证结果仍位于基准目录内。
     * <p>
     * 拒绝：NUL、绝对路径、盘符、{@code ..} 点段、隐藏路径段（以 {@code .} 开头）。
     * 注意：这里只做字面校验；如果目标已存在且可能是符号链接，读取/写入前应使用
     * {@link #resolveExistingWithin(String, String)}。
     */
    public static Path resolveWithin(String baseDir, String child) {
        Path base = normalizeBase(baseDir);
        String relative = requireSafeRelative(child);
        Path full = base.resolve(relative).normalize();
        ensureWithin(base, full);
        return full;
    }

    /**
     * 解析已存在的路径，除字面校验外还会解析符号链接，防止链接指向根目录之外。
     */
    public static Path resolveExistingWithin(String baseDir, String child) {
        Path base = normalizeBase(baseDir);
        Path candidate = resolveWithin(baseDir, child);
        if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return candidate;
        }
        try {
            ensureWithin(realPathForWrite(base), candidate.toRealPath());
            return candidate.toRealPath();
        } catch (IOException e) {
            throw new IllegalArgumentException("非法的文件路径", e);
        }
    }

    /**
     * 为“即将创建”的路径做校验：目标不存在时，向上找到最近的存在祖先，解析符号链接后再判断是否仍在根内。
     * <p>
     * 基准目录本身也可能尚不存在（例如按日期分层的新目录），此时按同样的方式解析基准目录，
     * 再比较两者，避免“最近存在祖先”天然位于基准目录之上而被误判为越界。
     */
    public static Path resolveForWriteWithin(String baseDir, String child) {
        Path base = normalizeBase(baseDir);
        Path candidate = resolveWithin(baseDir, child);
        ensureWithin(realPathForWrite(base), realPathForWrite(candidate));
        return candidate;
    }

    /**
     * 把路径中已存在的部分解析为真实路径（跟随符号链接），不存在的尾部原样接在后面。
     */
    private static Path realPathForWrite(Path path) {
        Path existing = path;
        while (existing != null && Files.notExists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            throw new IllegalArgumentException("非法的文件路径");
        }
        try {
            return existing.toRealPath().resolve(existing.relativize(path));
        } catch (IOException e) {
            throw new IllegalArgumentException("非法的文件路径", e);
        }
    }

    /**
     * 校验单个文件名/目录名（不接受任何分隔符），用于插件 key、站点 key 等。
     */
    public static String requireSimpleName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("名称不能为空");
        }
        if (name.indexOf('\0') >= 0 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.equals(".") || name.equals("..") || name.startsWith(".")) {
            throw new IllegalArgumentException("非法的名称");
        }
        return name;
    }

    private static Path normalizeBase(String baseDir) {
        if (baseDir == null || baseDir.isBlank()) {
            throw new IllegalArgumentException("基准目录不能为空");
        }
        if (baseDir.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("非法的文件路径");
        }
        return Paths.get(baseDir).toAbsolutePath().normalize();
    }

    private static String requireSafeRelative(String child) {
        if (child == null || child.isEmpty()) {
            return "";
        }
        if (child.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("非法的文件路径");
        }
        String normalized = child.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("非法的文件路径");
        }
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("非法的文件路径");
            }
            if (segment.startsWith(".")) {
                throw new IllegalArgumentException("非法的文件路径");
            }
        }
        return normalized.replace('/', java.io.File.separatorChar);
    }

    private static void ensureWithin(Path base, Path target) {
        if (!target.startsWith(base)) {
            throw new IllegalArgumentException("非法的文件路径");
        }
    }
}
