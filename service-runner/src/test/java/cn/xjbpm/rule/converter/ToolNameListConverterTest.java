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

package cn.xjbpm.rule.converter;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ToolNameListConverterTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class ToolNameListConverterTest {

    private final ToolNameListConverter converter = new ToolNameListConverter();

    @Test
    void roundTripsToolNames() {
        List<String> names = List.of("query_db", "mcp_demo_search", "plugin_weather_get_weather");

        String column = converter.convertToDatabaseColumn(names);

        assertThat(converter.convertToEntityAttribute(column)).containsExactlyElementsOf(names);
    }

    @Test
    void emptyListStoresNothing() {
        assertThat(converter.convertToDatabaseColumn(List.of())).isNull();
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
    }

    @Test
    void missingColumnReadsAsAnEmptyList() {
        assertThat(converter.convertToEntityAttribute(null)).isEmpty();
        assertThat(converter.convertToEntityAttribute("  ")).isEmpty();
    }
}
