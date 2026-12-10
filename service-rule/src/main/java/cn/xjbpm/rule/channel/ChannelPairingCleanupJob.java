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

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 过期配对码状态收敛。
 * <p>
 * 绑定校验本来就按过期时间过滤，所以这一步不影响正确性，只让流水表里的状态与事实一致，
 * 避免「pending 但其实早已过期」的记录被误当成还在等人绑定。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelPairingCleanupJob {

    private final ChannelIdentityService identityService;

    @Scheduled(cron = "${rule.channel.pairing-clean-cron:0 10 4 * * ?}")
    public void cleanup() {
        int expired = identityService.expireStalePairings();
        if (expired > 0) {
            log.info("过期配对码已置为失效 {} 条", expired);
        }
    }
}
