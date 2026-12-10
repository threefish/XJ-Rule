/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package cn.xjbpm.rule.service.config;

import java.util.Set;

/**
 * 配置快照已更新。只有需要主动重建资源的组件才订阅（例如 HttpClient 连接超时变化）；
 * 普通消费点直接读属性 bean 即可，不需要监听。
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public record SysConfigChangedEvent(Set<String> keys, long version) {
}
