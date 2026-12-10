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
 * 开始节点校验器
 * 触发器配置已从开始节点分离，此校验器仅做基本检查
 */
package cn.xjbpm.rule.node.validator;

import cn.xjbpm.rule.engine.definition.model.nodes.StartNode;
import cn.xjbpm.rule.engine.definition.validator.NodeValidator;

/**
 * StartNodeValidator服务
 *
 * @author 黄川 huchuc@vip.qq.com
 */
public class StartNodeValidator implements NodeValidator<StartNode> {

    @Override
    public void check(StartNode startNode) throws Exception {
        // 触发器配置已从开始节点分离，由独立的触发器管理页面负责校验
        // 开始节点不再需要校验触发器相关配置
    }
}
