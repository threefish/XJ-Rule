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

/**
 * 开始节点属性
 * 触发器配置已从开始节点分离，由独立的触发器管理页面配置
 */
package cn.xjbpm.rule.node;

import cn.xjbpm.rule.node.enums.TriggerMode;
import lombok.Data;

/**
 * StartNodeProperties服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
@Data
public class StartNodeProperties {

    /**
     * 触发方式（仅作为展示标记，实际触发由独立触发器管理）
     */
    private TriggerMode triggerMode;

}
