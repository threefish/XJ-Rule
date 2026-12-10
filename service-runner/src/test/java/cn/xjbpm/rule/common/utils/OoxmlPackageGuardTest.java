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

import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OOXML 压缩炸弹防护：按实测解压体积中断，正常文件仍可解析且句柄被释放
 */
class OoxmlPackageGuardTest {

    private static final long MB = 1024L * 1024L;

    @TempDir
    Path tempDir;

    @Test
    void rejectsSingleEntryExpandingPastLimit() throws IOException {
        // 单条目解压 100MB，超过 64MB 上限；压缩后只有 KB 级
        Path bomb = write(OoxmlZipBombs.bombWorkbook((int) (100 * MB), 1));
        assertThat(Files.size(bomb)).isLessThan(2 * MB);
        assertThatThrownBy(() -> OoxmlPackageGuard.openRead(bomb))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("压缩炸弹");
    }

    @Test
    void rejectsTotalExpansionWhenEveryEntryIsUnderLimit() throws IOException {
        // 5 个 55MB 条目各自都不超单条目上限，合计 275MB 超过 256MB 总量上限
        Path bomb = write(OoxmlZipBombs.bombWorkbook((int) (55 * MB), 5));
        assertThatThrownBy(() -> OoxmlPackageGuard.openRead(bomb))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("压缩炸弹");
    }

    @Test
    void rejectsTooManyEntries() throws IOException {
        Path bomb = write(OoxmlZipBombs.manyEntries(1001));
        assertThatThrownBy(() -> OoxmlPackageGuard.openRead(bomb))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("压缩炸弹");
    }

    @Test
    void legitWorkbookOpensAndReleasesTheFileHandle() throws Exception {
        Path xlsx = write(OoxmlZipBombs.legitWorkbook("合计", "100"));
        try (OPCPackage pkg = OoxmlPackageGuard.openRead(xlsx);
             XSSFWorkbook workbook = new XSSFWorkbook(pkg)) {
            XSSFSheet sheet = workbook.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("合计");
        }
        // Windows 上句柄没释放会直接删除失败
        Files.delete(xlsx);
    }

    @Test
    void poiOwnThresholdsAreTightened() {
        // POI 默认单条目 4GB、按本地大文件设计，这里收紧到与守卫一致
        assertThat(ZipSecureFile.getMaxEntrySize()).isEqualTo(64 * MB);
        assertThat(ZipSecureFile.getMaxFileCount()).isEqualTo(1000L);
    }

    private Path write(byte[] bytes) throws IOException {
        Path path = tempDir.resolve("sample-" + System.nanoTime() + ".xlsx");
        Files.write(path, bytes);
        return path;
    }
}
