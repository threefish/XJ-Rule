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

package cn.xjbpm.rule.channel;

import cn.xjbpm.rule.node.enums.TriggerMode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 通道回复出口注册表：按通道类型找到唯一出口。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Component
@Slf4j
public class ChannelReplyRegistry {

    private final Map<TriggerMode, ChannelReplyPort> ports = new EnumMap<>(TriggerMode.class);

    public ChannelReplyRegistry(List<ChannelReplyPort> replyPorts) {
        for (ChannelReplyPort port : replyPorts) {
            ChannelReplyPort exists = ports.put(port.channelType(), port);
            if (exists != null) {
                throw new IllegalStateException("通道回复出口重复注册: " + port.channelType());
            }
        }
        log.info("通道回复出口注册完成: {}", ports.keySet());
    }

    /**
     * @return 该通道没有回复出口时返回 null（如飞书当前只收不答）
     */
    public ChannelReplyPort find(TriggerMode channelType) {
        return channelType == null ? null : ports.get(channelType);
    }
}
