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

package cn.xjbpm.rule.constant;

import java.time.format.DateTimeFormatter;

/**
 * 时间格式与时区常量。
 * <p>
 * {@code ZONE_GMT8} 是固定偏移（无夏令时），用于 JSON 序列化；
 * {@code ZONE_ASIA_SHANGHAI} 是区域 ID，用于调度与业务时区。两者不可互换。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public final class TimeFormats {

    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    public static final String ZONE_GMT8 = "GMT+8";

    public static final String ZONE_ASIA_SHANGHAI = "Asia/Shanghai";

    public static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);

    private TimeFormats() {
    }
}
