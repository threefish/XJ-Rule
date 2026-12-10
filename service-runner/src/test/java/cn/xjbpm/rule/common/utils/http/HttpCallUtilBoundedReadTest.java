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
package cn.xjbpm.rule.common.utils.http;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * HttpCallUtilBoundedReadTest服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
class HttpCallUtilBoundedReadTest {

    @Test
    void failsWhenBodyExceedsLimit() {
        byte[] body = new byte[1024];
        assertThatThrownBy(() -> HttpCallUtil.readBounded(new ByteArrayInputStream(body), 100, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("超过");
    }

    @Test
    void truncatesWhenOverflowIsAllowed() throws Exception {
        byte[] body = new byte[1024];
        byte[] read = HttpCallUtil.readBounded(new ByteArrayInputStream(body), 100, false);
        assertThat(read).hasSize(100);
    }

    @Test
    void keepsBodyUnderLimit() throws Exception {
        byte[] read = HttpCallUtil.readBounded(new ByteArrayInputStream(new byte[50]), 100, true);
        assertThat(read).hasSize(50);
    }
}
