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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PathSafetyTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class PathSafetyTest {

    @TempDir
    Path tempDir;

    @Test
    void acceptsNestedPathInsideBase() {
        Path resolved = PathSafety.resolveWithin(tempDir.toString(), "a/b/c.txt");
        assertThat(resolved.toString()).startsWith(tempDir.toAbsolutePath().normalize().toString());
        assertThat(resolved.getFileName().toString()).isEqualTo("c.txt");
    }

    @Test
    void rejectsTraversalAndAbsolutePaths() {
        for (String bad : new String[]{"../outside.txt", "a/../../outside.txt", "/etc/passwd",
                "C:\\Windows\\win.ini", "a/\0b", ".env", ".git/config", "a//b"}) {
            assertThatThrownBy(() -> PathSafety.resolveWithin(tempDir.toString(), bad))
                    .as("path: %s", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void writeTargetNeedsExistingAncestorInsideBase() throws Exception {
        Files.createDirectories(tempDir.resolve("nested"));
        Path target = PathSafety.resolveForWriteWithin(tempDir.toString(), "nested/new/file.txt");
        assertThat(target.toString()).startsWith(tempDir.toAbsolutePath().normalize().toString());
    }

    @Test
    void writeTargetAllowsBaseThatDoesNotExistYet() {
        Path dateDir = tempDir.resolve("20261029");
        Path target = PathSafety.resolveForWriteWithin(dateDir.toString(), "123.json.gz");
        assertThat(target.toString()).isEqualTo(dateDir.resolve("123.json.gz").toString());

        Path nestedTarget = PathSafety.resolveForWriteWithin(dateDir.toString(), "sub/123.json.gz");
        assertThat(nestedTarget.toString()).isEqualTo(dateDir.resolve("sub/123.json.gz").toString());
    }

    @Test
    void writeTargetRejectsSymlinkEscape() throws Exception {
        Path outside = Files.createTempDirectory("path-safety-outside-write-");
        Path link = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (Exception e) {
            return;
        }
        try {
            assertThatThrownBy(() -> PathSafety.resolveForWriteWithin(tempDir.toString(), "link/new.txt"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void symlinkEscapeIsRejected() throws Exception {
        Path outside = Files.createTempDirectory("path-safety-outside-");
        Path secret = Files.writeString(outside.resolve("secret.txt"), "secret");
        Path link = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (Exception e) {
            // Windows 未开启开发者模式时无法创建符号链接，跳过该断言
            return;
        }
        try {
            assertThatThrownBy(() -> PathSafety.resolveExistingWithin(tempDir.toString(), "link/secret.txt"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(secret);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void simpleNameRejectsSeparatorsAndHiddenNames() {
        assertThat(PathSafety.requireSimpleName("plugin-1")).isEqualTo("plugin-1");
        for (String bad : new String[]{"", " ", "a/b", "a\\b", "..", ".hidden"}) {
            assertThatThrownBy(() -> PathSafety.requireSimpleName(bad))
                    .as("name: %s", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
