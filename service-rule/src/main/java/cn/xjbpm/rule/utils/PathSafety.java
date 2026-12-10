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

package cn.xjbpm.rule.utils;

import java.nio.file.Path;

/**
 * 路径安全工具（服务层入口，规则统一在 engine 的 {@code common.utils.PathSafety}）。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class PathSafety {

    private PathSafety() {
    }

    /**
     * 解析子路径并保证结果仍位于基准目录内，防止目录穿越
     */
    public static Path resolveWithin(String baseDir, String child) {
        return cn.xjbpm.rule.common.utils.PathSafety.resolveWithin(baseDir, child);
    }

    /**
     * 解析已存在的路径并校验符号链接不会逃逸基准目录
     */
    public static Path resolveExistingWithin(String baseDir, String child) {
        return cn.xjbpm.rule.common.utils.PathSafety.resolveExistingWithin(baseDir, child);
    }

    /**
     * 解析尚未存在的写入目标并校验符号链接不会逃逸基准目录
     */
    public static Path resolveForWriteWithin(String baseDir, String child) {
        return cn.xjbpm.rule.common.utils.PathSafety.resolveForWriteWithin(baseDir, child);
    }

    /**
     * 校验单个文件名/目录名不含路径分隔符
     */
    public static String requireSimpleName(String name) {
        return cn.xjbpm.rule.common.utils.PathSafety.requireSimpleName(name);
    }
}
